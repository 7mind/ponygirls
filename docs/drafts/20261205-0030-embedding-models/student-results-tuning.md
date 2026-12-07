# A student for 256 (and 128) dimensions: the training and the tuning split

Unit B3 of the campaign "embedding models", part B, stages 1 and 2 (2026-12-05, 16:10 UTC onward). The plan is
`student-training-plan.md` beside this file; its section 12 holds the rulings and the amendments A1 to A12, 12.5
the four points settled after the reviewer's check, 12.6 the threshold of the controls, 12.7 A7 as amended for an
answer of the judge without a grade. **The final test is not in this report**: no held-out query and no query
asked after the benchmark's limit was embedded, ranked, graded or printed. (The held-out rows were parsed in
memory by the lookup of the tuning queries' clusters: section 4 says how.) The tuning split's figures of a
trained student are for choosing a recipe and for nothing else.

Aggregates only: no query, no piece, no id of a session. Marks as in the plan: **[R]** read or run, **[D]** a
definition, **[I]** inferred. "N" is the neighbouring embedding repository (its local branch `b3-domain-stage`,
commit `1461738`, in a work tree under the unit's private directory `student/`); "the harness" is
`scripts/embedding-benchmark/`; "the corpus" is the benchmark's sample (3,953 sessions, 1,858,117 pieces); "the
start" is the October stage-1 student. Values of measures are points of the 0 to 100 scale.

## 1. Outcome

- **Stage 1.** 4,118 sessions outside the benchmark's sample gave 1,432,820 passages and 418,025 written queries
  (416,025 trained on), with the teacher's vectors for all of them. The conversion was asserted (A8) and every
  control held against a threshold fixed before it was read (sections 2 and 3).
- **Stage 2.** Six runs (K, LK and LK128, seeds 1 and 2; 1,625 steps, an hour each) ended finite; each was
  delivered, then scored at the four widths on the unit's copy of the tuning run and on the reserved run.
- **All three recipes are eligible, and LK is chosen: its seed-1 checkpoint**, recorded once with every file's
  SHA-256 (section 6). On the tuning split, against the stock model at 768 over the same queries:

| | R+T nDCG@10 at 256 | R+T nDCG@10 at 128 | S recall@10 at 256 | H nDCG@10 at 256 | R+T nDCG@10 at 256, reserved run |
|---|---|---|---|---|---|
| **LK, seed 1 (chosen)** | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) | +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) | +12.14 (+9.84 to +14.44) | +17.68 (+12.61 to +22.89) | +10.66 (+7.41 to +14.03; clustered +6.76 to +15.36) |
| LK, seed 2 | +10.58 (+7.17 to +14.07; clustered +6.80 to +15.33) | +10.60 (+7.20 to +14.11; clustered +6.44 to +15.73) | +12.22 (+9.84 to +14.52) | +18.44 (+13.70 to +23.31) | +9.72 (+6.37 to +13.17; clustered +5.62 to +14.41) |
| LK128, seeds 1 and 2 | +10.11 and +9.73 | +10.45 and +10.28 | +11.81 and +12.06 | +17.75 and +18.12 | +9.63 and +9.03 |
| K, seeds 1 and 2 | +8.55 and +8.58 | +8.42 and +8.34 | +3.04 and +3.04 | +16.68 and +17.99 | +8.03 and +7.62 |
| the start (October student) | +2.13 (-0.56 to +4.91; clustered -0.06 to +4.80) | -0.36 (-3.19 to +2.50; clustered -3.23 to +2.91) | -0.66 (-2.95 to +1.56) | +13.93 (+9.25 to +18.86) | +1.71 (-1.07 to +4.51; clustered -1.29 to +4.68) |
| the stock model at that width | -3.10 (-5.00 to -1.28; clustered -4.91 to -1.02) | -11.59 (-14.20 to -9.04; clustered -14.13 to -8.91) | -4.02 (-5.66 to -2.38) | -2.89 (-6.02 to +0.15) | -3.04 (-5.12 to -0.94; clustered -5.24 to -0.38) |

- **These are selection figures and no claim.** They are the best of three recipes on the queries that chose
  among them; a tuning query's family may have sessions in the training data; one judge graded them, the model
  that wrote the training queries. What a student for 256 dimensions is worth is the final test's to say
  (section 12), on queries that none of these figures rests on. (The held-out rows among them were parsed in
  memory; nothing of them was embedded, ranked, graded, printed or written: section 4.)
- **What the figures already show apart from that**: without the 14 scored queries whose text a training passage
  holds, the chosen checkpoint has +9.33 at 256 (section 7); on the reserved run, +10.66; of relevant sessions of
  families without a training session its top ten finds 6 points more than the baseline's, of the others 10
  (section 5); a little more than half of the pooled gain is Chronicle's 46 queries' (section 5).
- **The price**: on 27 public tasks the chosen checkpoint is 0.4 below the start at 256, 1.4 on retrieval
  (section 10).
- **One answer of the judge held no grade.** The reading stopped (A7); the coordinator amended A7 before any
  figure of an arm was read, and not blind: it was known which arms the pair touches and by how much a value
  could move, from a comparison that printed counts and spreads and no figure of an arm. The pair's second answer
  has a grade (section 9; plan 12.7).
- **Nothing was cut.** 28.4 GPU-hours so far (section 11). The unit stops here; stage 3 is by the coordinator's
  word, not before 2026-12-08T01:00:00Z (amended: 12.10).

## 2. The training data

All **[R]**; private files under `student/train/`; scripts `student_sessions.py`, `student_corpus.py`,
`student_queries.py`; N's builder with `--keep-trailing-whitespace --max-len 2048 --heldout-queries 2000`.

| Step | Count |
|---|---:|
| Sessions outside the sample that pass the rules and the reserve (plan 12.2); read, one a producer id; kept by A1 | 4,368; 4,118; 4,118 |
| Pieces of the kept sessions, each of a transcript record timed before the cut | 1,687,467 |
| left out: equal, trailing white space apart, to a piece of the corpus (rule (e)) | 188,708 |
| left out: a repeat of an earlier passage | 65,554 |
| left out: holds a multimodal placeholder; empty; more than 2,048 tokens | 256; 107; 22 |
| **Passages of the pool** (median 515 tokens under the document prompt, 99 % at most 1,112, longest 2,044) | 1,432,820 |
| of them: end in white space; are texts of several families (a group of their own, no query's source) | 311,099; 3,732 |
| Passages that may be a source (400 bytes or more, one family); sources drawn (at most 200 a session, 4,108 sessions) | 1,173,843; 564,016 |
| Queries written (question, keywords, string, instruction) | 471,481 (128,865; 131,839; 120,115; 90,662) |
| dropped: equal to a tuning query (R, T, H); to a query of slice S; holds a placeholder | 22; 0; 0 |
| dropped: a string in more than 3 of 20,000 sampled passages of other families | 10,261 |
| dropped: equal, folded, to an earlier written query | 43,173 |
| **Queries of the table** (question, keywords, string, instruction) | 418,025 (125,972; 115,057; 86,569; 90,427) |
| held out by the builder with their source passages; training queries; steps of a run (256 queries a step) | 2,000; 416,025; 1,625 |
| Passages no training query of their family carries (7 families without one): left out | 9 |
| **Passages of the table**; groups (197 families and 3,732 texts of several families) | 1,432,811; 3,929 |
| Anchor rows of N's stage-1 corpus (similarity, classification, clustering), one epoch's draw; held-out anchor rows | 416,000 + 208,000 + 208,000; 4,959 |
| Rows of the corpus file; tokens in the token cache | 2,687,795; 732.1 million |
| Teacher vectors (4,096 dimensions, the harness's reference path): queries, passages | 418,025; 1,432,811 |

- **The plan's estimates** were 1.48 million passages, 560,000 sources and 470,000 queries kept. The passages and
  sources came out as estimated; the queries are fewer because one in eleven written queries repeats an earlier
  one (keywords and strings are short), which the hundred sessions of part A could not show. A run has 1,625
  steps where the plan said about 1,800.
- **The writer** kept 83.6 % of the sources: 91 % of the questions, 94 % of the keywords, 85 % of the strings and
  64 % of the instructions (its instructions are often longer than the 24 words the filter allows: 47,899 first
  answers; 14,233 second answers were kept). A written query has 11, 3, 3 and 22 words at the median.
- **A8, the conversion asserted [R]** (`student_corpus.py check`, before the teacher's vectors): all eleven
  assertions hold. The builder cut no passage (`passage_cap`: all 1,432,811 under `fits`) and dropped no query and
  no result; the passage rows are the table's texts, 311,099 of them ending in white space as in the input; the
  groups are in one-to-one relation with the 197 families and the 3,732 texts of several families; the held-out
  rows are 2,000 queries and their 2,000 sources and no other; the longest list of results has 35 (median 3). The
  same check **fails** on a corpus built without `--keep-trailing-whitespace` (six assertions; trial corpus).
- **Left out for want of a training query of their family**: 9 passages (0.0006 % of the pool). **Texts of
  several families**, which can be a negative for a query of one of their own families (plan 12.5): 0.26 %.

**The stated limits, counted [R]** (`student_audit.py`; the plan's 3.2 and 3.6):

- **Near-equal text.** Of 20,000 seeded training passages, 19,647 have a line of 40 bytes or more; of their
  165,354 such lines, 67,718 (41.0 %) are a line of a piece of the corpus. 6,754 of the passages (34 %) share one
  line or more with the corpus, 4,657 (23 %) half of their long lines or more, 1,199 (6 %) all of them. Rule (e)
  removed the passages that are a corpus piece as a whole; the same files, outputs and prompts cut at other
  offsets remain. **The corpus is not unseen text for a trained student**, in the whole-corpus run and in the
  reserved run alike: the reserved run is a restricted ranking over families none of whose sessions was trained
  on (plan 12.5), and nothing more.
- **Haystack's records.** Of the 602 records with a description, 588 distinct beginnings were looked for (the
  first 100 characters of a description of 40 bytes or more): a training passage holds 335 of them, and 842
  passages hold one. The guard's corpus is not trained on, and it is not unseen either.
- **Tuning queries in training passages (A2)**: section 7.

## 3. The controls of the training

All held; none was read before its threshold was fixed (plan 12.6). `student_controls.py`; figures of the real
sample **[R]**.

| Control | Figure | Threshold | Holds |
|---|---|---|---|
| 7.1 token cache against the harness's tokenization (10,000 query rows, 10,496 passage rows with the 500 longest; 2,156 end in white space) | 0 rows differ | 0 | yes |
| 7.1 N's own check of the cache (20,493 rows of every mode) | 0 mismatches | 0 | yes |
| A9 (i) 20 steps at learning rate 0 on the real data against the start | 413 of 413 tensors equal | all | yes |
| A9 (ii) packed encoder against harness, 4,200 rows: smallest cosine at 768, 512, 256, 128 | 0.99958, 0.99958, 0.99963, 0.99972 | at least 0.999 | yes |
| A9 (iii) teacher array against vectors computed anew, 2,100 rows, 4,096 dimensions | 0.99967 | at least 0.999 | yes |
| A9 (iv) delivered zero-step directory against the benchmark's stored vectors of the start, 2,200 pieces: 768, 512, 256, 128 | 0.99991, 0.99991, 0.99992, 0.99994 | twice the distance of the start's own directory embedded anew: the same four figures | yes |

| Control | First percentile, median (768; 512; 256; 128) | The same rows by one path, whole and in halves: smallest |
|---|---|---|
| (ii) | 0.99986, 0.99994; 0.99986, 0.99994; 0.99987, 0.99995; 0.99989, 0.99996 | 0.99989; 0.99989; 0.99990; 0.99992 |
| (iii) | 0.99983, 1.00000 | 1.00000 |
| (iv) | 0.99994, 1.00000; 0.99994, 1.00000; 0.99995, 1.00000; 0.99996, 1.00000 | (its threshold's pair) |

**That 0.999 can fail [R]** (`student_controls.py wrong`, `faults`; read before the controls): the control's own
side against a deliberately wrong computation of the same rows. Smallest cosine, and the largest in brackets:

| Wrong computation | 768 | 512 | 256 | 128 |
|---|---|---|---|---|
| (ii) the text under the other kind's prefix | 0.755 (0.994) | 0.750 (0.994) | 0.754 (0.995) | 0.761 (0.996) |
| (ii) the text without a prefix | 0.563 (0.988) | 0.564 (0.988) | 0.583 (0.990) | 0.575 (0.991) |
| (ii) the 200 longest passages cut at half of their tokens | 0.755 (0.993) | 0.760 (0.994) | 0.773 (0.995) | 0.781 (0.996) |
| (ii) the vector of the neighbouring row | 0.026 (0.991) | 0.037 (0.991) | 0.027 (0.992) | 0.008 (0.994) |
| (iii) the teacher's vector of the neighbouring row (4,096) | 0.126 (0.965) | | | |
| (iii) the query without the teacher's instruction (4,096) | 0.583 (0.961) | | | |

Every fault is seen (smallest below 0.999) and none barely (none at 0.99 or above); under every one of them even
the least moved row is below the threshold. What the controls do not show: that gradients are right (the reviewer's
word on A9), and anything of the test.

**The rehearsal.** Before the real corpus existed, stage 1's chain ran on a trial corpus of 100 kept sessions
(10,970 queries, 29,982 passages): it found that two computations by one path are nearly one computation, and
the threshold of (ii) and (iii) was fixed at 0.999 on the trial's figures (plan 12.6) before any real control ran.
The trial is evidence of nothing else.

## 4. The six runs

N's trainer (`distill/train_fast.py` at `1461738`), one epoch over the 416,025 training queries, 1,625 steps, batch
of 256 queries with their passages and 512 random passages, the three anchor blocks, learning rate 1e-5, widths
768, 512, 256 and 128, `--max-len 2048`, `--positive-k 1`; the flags are `student-env/flags.sh` beside the scripts.
K: the teacher's distribution alone (weights of the widths 1, 1, 2, 2). LK: K and the label term (which passage a
query was written from; negatives of the positive's group masked). LK128: LK with the widths' weights 1, 1, 1, 4.

All six ran to the last step (the trainer logs every tenth step and the last, 1,624), 59 to 60 minutes each on one
GPU: five side by side from 18:05 UTC and the sixth, LK128 with seed 2, from 19:08 on the first GPU that was
freed (GPU 7 had gone to another unit). **Control 7.3 holds for each [R]**: no logged value and no saved tensor is
not finite (`student_controls.py run`). Each run's delivered directory (the run's `model/` with the stock
tokenizer's limit; twelve files, each hashed) was made before the first of its vectors was computed (ruling 6):
the queue starts a model's first embedding job only after `student_deliver.py make` has ended.

| Run | Logged steps, last; seconds | Loss: first; last ten | Divergence to the teacher at 256, 128: first; last ten | Label term at 256, 128: first; last ten | 7.3: values, tensors not finite | Delivered directory |
|---|---|---|---|---|---|---|
| K-s1 | 164, 1624; 3567 | 1.085; 0.415 | 0.632; 0.204, 0.762; 0.245 | –, – | 0 of 2788, 0 of 413 | `eb057e1734ec6996` |
| K-s2 | 164, 1624; 3594 | 1.044; 0.422 | 0.605; 0.208, 0.728; 0.250 | –, – | 0 of 2788, 0 of 413 | `4184189e135a1100` |
| LK-s1 | 164, 1624; 3591 | 4.968; 2.084 | 0.632; 0.574, 0.762; 0.649 | 2.527; 0.701, 2.886; 0.829 | 0 of 3444, 0 of 413 | `2e08b0ba9f302fb1` |
| LK-s2 | 164, 1624; 3564 | 4.945; 2.046 | 0.605; 0.583, 0.728; 0.659 | 2.542; 0.664, 2.874; 0.793 | 0 of 3444, 0 of 413 | `b10658ab1d048688` |
| LK128-s1 | 164, 1624; 3564 | 6.061; 2.553 | 0.632; 0.581, 0.762; 0.637 | 2.527; 0.716, 2.886; 0.815 | 0 of 3444, 0 of 413 | `79616b26adb79efc` |
| LK128-s2 | 164, 1624; 3549 | 6.018; 2.511 | 0.605; 0.588, 0.728; 0.646 | 2.542; 0.681, 2.874; 0.781 | 0 of 3444, 0 of 413 | `a7421866cbe6e500` |

**The trainer's agreement report [R]**, on the builder's held-out rows, which no run trained on: the 2,000 written
queries and their 2,000 source passages (for each query, the share of the teacher's ten nearest passages that
the student's ten, or hundred, nearest hold; and the rank correlation of the student's with the teacher's
similarities over 200,000 random pairs), and the 4,959 held-out anchor rows (the same correlation, with the
stage-1 teacher). The first row is the start's own, from a run of 20 steps at learning rate 0 whose saved
tensors equal the start's (413 of 413).

| Run | Teacher's ten nearest in the student's ten: 768, 512, 256, 128 | In the student's hundred: 256, 128 | Rank correlation of similarities, retrieval rows: 768, 256, 128 | Anchor rows at 256: similarity, classification, clustering |
|---|---|---|---|---|
| the start | 0.388, 0.384, 0.357, 0.300 | 0.774, 0.697 | 0.646, 0.639, 0.618 | 0.900, 0.457, 0.847 |
| K-s1 | 0.567, 0.567, 0.555, 0.515 | 0.954, 0.936 | 0.894, 0.885, 0.867 | 0.898, 0.457, 0.844 |
| K-s2 | 0.567, 0.566, 0.554, 0.514 | 0.953, 0.934 | 0.895, 0.887, 0.870 | 0.898, 0.456, 0.841 |
| LK-s1 | 0.438, 0.437, 0.427, 0.395 | 0.854, 0.824 | 0.748, 0.742, 0.732 | 0.898, 0.457, 0.844 |
| LK-s2 | 0.440, 0.440, 0.428, 0.397 | 0.856, 0.825 | 0.752, 0.747, 0.736 | 0.898, 0.455, 0.842 |
| LK128-s1 | 0.438, 0.436, 0.426, 0.399 | 0.851, 0.829 | 0.748, 0.741, 0.734 | 0.896, 0.456, 0.842 |
| LK128-s2 | 0.439, 0.440, 0.427, 0.402 | 0.855, 0.833 | 0.751, 0.745, 0.737 | 0.896, 0.455, 0.841 |

- **K moves to the teacher, LK to the labels.** K brings the divergence to the teacher at 256 from 0.63 to 0.20;
  in LK and LK128 it barely moves (0.63 to 0.58) while the label term falls from 2.5 to 0.7. On the held-out
  queries K's ten nearest hold 55 % of the teacher's ten at 256 and LK's 43 % (the start's: 36 %).
- **The anchors held.** The anchor rows agree with the stage-1 teacher as they do for the start
  (0.900, 0.457, 0.847 at 256 for similarity, classification and clustering): every run is within 0.006 of it.
- **Seeds differ little**: by at most 0.005 in each of the report's 24 figures. LK128's weighting shows as
  0.004 more of the teacher's ten at 128 than LK has, and 0.001 less at 256.

## 5. The tuning split

**What is compared [D].** As in the benchmark (`benchmark-results-tuning.md`): R are Chronicle's 54 real tuning
queries (46 scored), T Haystack's 170 carried to Chronicle's corpus, H the same 170 on Haystack's own records, S
1,219 written queries, each with the session its passage is of. A difference is to the stock model at 768
dimensions (`eg2-768`) over the same queries, with the benchmark's 95 % interval over single queries (10,000
resamples), which the selection reads (plan 5; A11), and beside it the interval that resamples clusters of
queries. The rule: P, R+T nDCG@10 at least −1.0 with the interval's lower end at least −2.0; C, S recall@10 of
the target, the same bounds; G, H nDCG@10 with an interval not entirely below zero. Each model was scored from its
delivered directory, made and hashed before any of its vectors existed (ruling 6).

**What the clustered interval read [R]** (added after the reviewer's check of the final test's code, its finding
8). The cluster of a tuning query is the family of the session that asked it. The lookup that this reading used
parsed every row of the benchmark's dataset of queries in memory, the held-out rows and their text among them, and
used the tuning rows. Of a held-out row nothing was embedded, ranked, graded, printed or written, and no figure
here depends on one. The lookup reads a table of the tuning rows alone now (the plan's 12.9, point 8).

Rows: the six models (recipe and seed), then two arms of the benchmark measured again on the grown pool:
`student`, the start (the October stage-1 student), and `eg2`, the stock model at the table's width. P, C and G
are the rule's three conditions, on the interval over single queries (which the selection reads) and, in the last
column, on the interval that resamples clusters.

**Pairs without a grade, for every table of this report: none.** One pair's first answer held no grade and its
second has one (A7 as amended; section 9). That pair stands in six top lists of the whole-corpus run (LK's and
LK128's at 768 and 512) and in 13 of the reserved run (among them LK's and LK128's at 256, both seeds, and
LK128's at 128, seed 1). The envelope over the four grades was not needed, so no figure has a range.

**256 dimensions, whole corpus: difference to eg2-768 (95 % interval; clustered interval)**

| Model | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions (P, C, G) | On the clustered interval |
|---|---|---|---|---|---|
| K-s1 | +8.55 (+5.38 to +11.84; clustered +5.80 to +11.80) | +3.04 (+0.82 to +5.33; clustered +0.72 to +5.35) | +16.68 (+12.10 to +21.36; clustered +10.38 to +22.21) | P yes C yes G yes | P yes C yes G yes |
| K-s2 | +8.58 (+5.40 to +11.88; clustered +5.58 to +12.17) | +3.04 (+0.82 to +5.25; clustered +0.78 to +5.31) | +17.99 (+13.27 to +22.85; clustered +11.68 to +23.50) | P yes C yes G yes | P yes C yes G yes |
| LK-s1 | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) | +12.14 (+9.84 to +14.44; clustered +9.84 to +14.62) | +17.68 (+12.61 to +22.89; clustered +9.85 to +23.75) | P yes C yes G yes | P yes C yes G yes |
| LK-s2 | +10.58 (+7.17 to +14.07; clustered +6.80 to +15.33) | +12.22 (+9.84 to +14.52; clustered +9.84 to +14.74) | +18.44 (+13.70 to +23.31; clustered +10.70 to +24.46) | P yes C yes G yes | P yes C yes G yes |
| LK128-s1 | +10.11 (+6.83 to +13.48; clustered +6.38 to +14.59) | +11.81 (+9.52 to +14.11; clustered +9.49 to +14.31) | +17.75 (+12.72 to +22.90; clustered +10.29 to +23.54) | P yes C yes G yes | P yes C yes G yes |
| LK128-s2 | +9.73 (+6.36 to +13.18; clustered +5.77 to +14.56) | +12.06 (+9.68 to +14.44; clustered +9.70 to +14.52) | +18.12 (+13.38 to +23.01; clustered +10.74 to +23.92) | P yes C yes G yes | P yes C yes G yes |
| student | +2.13 (-0.56 to +4.91; clustered -0.06 to +4.80) | -0.66 (-2.95 to +1.56; clustered -2.99 to +1.65) | +13.93 (+9.25 to +18.86; clustered +6.94 to +19.68) | P yes C no G yes | P yes C no G yes |
| eg2 | -3.10 (-5.00 to -1.28; clustered -4.91 to -1.02) | -4.02 (-5.66 to -2.38; clustered -5.86 to -2.25) | -2.89 (-6.02 to +0.15; clustered -6.02 to +0.49) | P no C no G yes | P no C no G yes |

R+T nDCG@10: 216 queries with a value in 48 clusters, 0 scored queries without one, baseline 44.38; S recall@10: 1219
queries with a value in 818 clusters, 0 scored queries without one, baseline 68.66; H nDCG@10: 143 queries with a
value in 32 clusters, 27 scored queries without one, baseline 29.72.

**256 dimensions, reserved run: difference to eg2-768 (95 % interval; clustered interval)**

| Model | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions (P, C, G) | On the clustered interval |
|---|---|---|---|---|---|
| K-s1 | +8.03 (+5.14 to +11.06; clustered +4.94 to +11.37) | +4.78 (+1.44 to +8.37; clustered +1.50 to +8.27) | +16.68 (+12.10 to +21.36; clustered +10.38 to +22.21) | P yes C yes G yes | P yes C yes G yes |
| K-s2 | +7.62 (+4.66 to +10.72; clustered +4.53 to +11.17) | +4.31 (+0.72 to +7.89; clustered +0.85 to +7.80) | +17.99 (+13.27 to +22.85; clustered +11.68 to +23.50) | P yes C yes G yes | P yes C yes G yes |
| LK-s1 | +10.66 (+7.41 to +14.03; clustered +6.76 to +15.36) | +11.00 (+7.42 to +14.59; clustered +7.58 to +14.60) | +17.68 (+12.61 to +22.89; clustered +9.85 to +23.75) | P yes C yes G yes | P yes C yes G yes |
| LK-s2 | +9.72 (+6.37 to +13.17; clustered +5.62 to +14.41) | +11.48 (+7.89 to +15.07; clustered +7.89 to +15.20) | +18.44 (+13.70 to +23.31; clustered +10.70 to +24.46) | P yes C yes G yes | P yes C yes G yes |
| LK128-s1 | +9.63 (+6.40 to +12.94; clustered +5.73 to +14.17) | +10.53 (+6.94 to +14.11; clustered +7.11 to +14.16) | +17.75 (+12.72 to +22.90; clustered +10.29 to +23.54) | P yes C yes G yes | P yes C yes G yes |
| LK128-s2 | +9.03 (+5.71 to +12.49; clustered +4.76 to +13.81) | +11.72 (+8.13 to +15.31; clustered +8.12 to +15.50) | +18.12 (+13.38 to +23.01; clustered +10.74 to +23.92) | P yes C yes G yes | P yes C yes G yes |
| student | +1.71 (-1.07 to +4.51; clustered -1.29 to +4.68) | +2.15 (-1.20 to +5.50; clustered -1.45 to +5.62) | +13.93 (+9.25 to +18.86; clustered +6.94 to +19.68) | P yes C yes G yes | P yes C yes G yes |
| eg2 | -3.04 (-5.12 to -0.94; clustered -5.24 to -0.38) | -4.55 (-7.18 to -1.91; clustered -7.43 to -1.78) | -2.89 (-6.02 to +0.15; clustered -6.02 to +0.49) | P no C no G yes | P no C no G yes |

R+T nDCG@10: 215 queries with a value in 48 clusters, 0 scored queries without one, baseline 40.78; S recall@10: 418
queries with a value in 296 clusters, 0 scored queries without one, baseline 78.47; H nDCG@10: 143 queries with a
value in 32 clusters, 27 scored queries without one, baseline 29.72.

**128 dimensions, whole corpus: difference to eg2-768 (95 % interval; clustered interval)**

| Model | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions (P, C, G) | On the clustered interval |
|---|---|---|---|---|---|
| K-s1 | +8.42 (+5.23 to +11.81; clustered +5.20 to +12.45) | -1.89 (-4.18 to +0.41; clustered -4.39 to +0.49) | +19.55 (+14.45 to +24.66; clustered +11.84 to +25.86) | P yes C no G yes | P yes C no G yes |
| K-s2 | +8.34 (+5.23 to +11.68; clustered +4.99 to +12.46) | -1.64 (-3.94 to +0.66; clustered -4.13 to +0.69) | +19.82 (+14.69 to +25.05; clustered +12.59 to +26.09) | P yes C no G yes | P yes C no G yes |
| LK-s1 | +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) | +7.88 (+5.50 to +10.25; clustered +5.48 to +10.40) | +21.04 (+15.49 to +26.46; clustered +12.56 to +27.40) | P yes C yes G yes | P yes C yes G yes |
| LK-s2 | +10.60 (+7.20 to +14.11; clustered +6.44 to +15.73) | +8.61 (+6.23 to +10.99; clustered +6.22 to +11.08) | +23.70 (+17.97 to +29.38; clustered +14.75 to +30.39) | P yes C yes G yes | P yes C yes G yes |
| LK128-s1 | +10.45 (+7.19 to +13.87; clustered +6.55 to +15.41) | +7.88 (+5.41 to +10.34; clustered +5.39 to +10.48) | +21.44 (+16.06 to +26.71; clustered +13.62 to +27.45) | P yes C yes G yes | P yes C yes G yes |
| LK128-s2 | +10.28 (+6.92 to +13.77; clustered +6.36 to +15.23) | +8.37 (+5.99 to +10.75; clustered +5.99 to +10.82) | +23.58 (+17.86 to +29.27; clustered +14.79 to +30.13) | P yes C yes G yes | P yes C yes G yes |
| student | -0.36 (-3.19 to +2.50; clustered -3.23 to +2.91) | -8.20 (-10.66 to -5.82; clustered -10.85 to -5.65) | +17.58 (+12.19 to +23.03; clustered +8.60 to +24.30) | P no C no G yes | P no C no G yes |
| eg2 | -11.59 (-14.20 to -9.04; clustered -14.13 to -8.91) | -18.70 (-21.25 to -16.24; clustered -21.69 to -15.91) | -0.95 (-5.19 to +3.39; clustered -5.51 to +2.66) | P no C no G yes | P no C no G yes |

R+T nDCG@10: 216 queries with a value in 48 clusters, 0 scored queries without one, baseline 44.38; S recall@10: 1219
queries with a value in 818 clusters, 0 scored queries without one, baseline 68.66; H nDCG@10: 143 queries with a
value in 32 clusters, 27 scored queries without one, baseline 29.72.

**128 dimensions, reserved run: difference to eg2-768 (95 % interval; clustered interval)**

| Model | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions (P, C, G) | On the clustered interval |
|---|---|---|---|---|---|
| K-s1 | +8.23 (+5.07 to +11.50; clustered +4.80 to +12.10) | +1.44 (-2.39 to +5.26; clustered -2.39 to +5.15) | +19.55 (+14.45 to +24.66; clustered +11.84 to +25.86) | P yes C no G yes | P yes C no G yes |
| K-s2 | +8.53 (+5.47 to +11.73; clustered +5.32 to +12.20) | +0.72 (-3.11 to +4.55; clustered -3.17 to +4.49) | +19.82 (+14.69 to +25.05; clustered +12.59 to +26.09) | P yes C no G yes | P yes C no G yes |
| LK-s1 | +8.79 (+5.35 to +12.30; clustered +5.10 to +13.02) | +6.22 (+2.87 to +9.57; clustered +2.92 to +9.69) | +21.04 (+15.49 to +26.46; clustered +12.56 to +27.40) | P yes C yes G yes | P yes C yes G yes |
| LK-s2 | +9.11 (+5.72 to +12.65; clustered +5.49 to +13.20) | +7.66 (+4.31 to +11.00; clustered +4.31 to +11.17) | +23.70 (+17.97 to +29.38; clustered +14.75 to +30.39) | P yes C yes G yes | P yes C yes G yes |
| LK128-s1 | +9.37 (+5.99 to +12.88; clustered +5.81 to +13.34) | +6.94 (+3.59 to +10.29; clustered +3.66 to +10.33) | +21.44 (+16.06 to +26.71; clustered +13.62 to +27.45) | P yes C yes G yes | P yes C yes G yes |
| LK128-s2 | +9.13 (+5.77 to +12.62; clustered +5.57 to +13.01) | +7.42 (+4.07 to +10.77; clustered +4.10 to +10.83) | +23.58 (+17.86 to +29.27; clustered +14.79 to +30.13) | P yes C yes G yes | P yes C yes G yes |
| student | -1.46 (-4.46 to +1.52; clustered -4.53 to +1.72) | -4.55 (-8.61 to -0.48; clustered -8.59 to -0.67) | +17.58 (+12.19 to +23.03; clustered +8.60 to +24.30) | P no C no G yes | P no C no G yes |
| eg2 | -11.46 (-14.03 to -8.97; clustered -14.14 to -8.66) | -15.31 (-19.38 to -11.24; clustered -19.47 to -11.36) | -0.95 (-5.19 to +3.39; clustered -5.51 to +2.66) | P no C no G yes | P no C no G yes |

R+T nDCG@10: 215 queries with a value in 48 clusters, 0 scored queries without one, baseline 40.78; S recall@10: 418
queries with a value in 296 clusters, 0 scored queries without one, baseline 78.47; H nDCG@10: 143 queries with a
value in 32 clusters, 27 scored queries without one, baseline 29.72.

**The same differences with a query without a value counted as zero for every arm (256 dimensions)**

| Model | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run |
|---|---:|---:|---:|
| K-s1 | +8.55 | +14.03 | +8.03 |
| K-s2 | +8.58 | +15.13 | +7.62 |
| LK-s1 | +10.95 | +14.87 | +10.66 |
| LK-s2 | +10.58 | +15.51 | +9.72 |
| LK128-s1 | +10.11 | +14.93 | +9.63 |
| LK128-s2 | +9.73 | +15.24 | +9.03 |
| student | +2.13 | +11.72 | +1.71 |
| eg2 | -3.10 | -2.43 | -3.04 |

**Share of a query's relevant sessions that the top ten holds (whole-corpus run, R and T): difference to eg2-768**

| Arm | of the reserved corpus (200 queries) | of the other sessions (213 queries) |
|---|---|---|
| K-s1-256 | +3.56 (-0.32 to +7.53; clustered -0.63 to +7.42) | +8.77 (+4.95 to +12.67; clustered +4.00 to +14.19) |
| K-s1-128 | +4.89 (+0.63 to +9.22; clustered +0.82 to +8.93) | +7.17 (+3.45 to +10.96; clustered +2.92 to +11.82) |
| K-s2-256 | +3.77 (-0.28 to +7.94; clustered -0.13 to +7.52) | +8.45 (+4.72 to +12.21; clustered +3.67 to +13.63) |
| K-s2-128 | +5.58 (+1.27 to +9.99; clustered +1.23 to +9.83) | +7.15 (+3.56 to +10.86; clustered +2.65 to +12.10) |
| LK-s1-256 | +5.98 (+2.21 to +9.90; clustered +1.17 to +10.06) | +9.89 (+6.06 to +13.78; clustered +5.54 to +15.09) |
| LK-s1-128 | +5.36 (+1.38 to +9.53; clustered +0.77 to +9.54) | +8.98 (+5.10 to +12.86; clustered +4.35 to +14.38) |
| LK-s2-256 | +5.85 (+2.03 to +9.82; clustered +1.23 to +9.84) | +10.19 (+6.40 to +14.03; clustered +5.73 to +15.71) |
| LK-s2-128 | +5.77 (+1.77 to +9.98; clustered +1.54 to +9.96) | +9.38 (+5.37 to +13.46; clustered +4.47 to +15.13) |
| LK128-s1-256 | +4.82 (+0.87 to +8.88; clustered -0.75 to +9.51) | +9.18 (+5.58 to +12.83; clustered +4.76 to +14.47) |
| LK128-s1-128 | +5.79 (+1.68 to +10.03; clustered +1.55 to +9.66) | +9.92 (+6.06 to +13.88; clustered +5.09 to +15.36) |
| LK128-s2-256 | +4.65 (+0.80 to +8.68; clustered -0.42 to +8.97) | +9.84 (+6.16 to +13.51; clustered +5.63 to +14.90) |
| LK128-s2-128 | +5.36 (+1.46 to +9.45; clustered +1.02 to +9.42) | +9.68 (+5.91 to +13.45; clustered +5.02 to +15.14) |
| student-256 | -1.02 (-4.81 to +2.87; clustered -5.10 to +2.87) | +3.74 (+0.53 to +6.92; clustered +0.67 to +7.13) |
| student-128 | -1.08 (-5.05 to +3.07; clustered -6.17 to +4.23) | +1.12 (-2.10 to +4.26; clustered -2.26 to +4.67) |
| eg2-256 | -1.49 (-4.73 to +1.85; clustered -5.00 to +2.04) | -2.26 (-4.69 to +0.03; clustered -4.60 to -0.03) |
| eg2-128 | -8.31 (-12.11 to -4.40; clustered -12.40 to -4.00) | -7.28 (-10.30 to -4.35; clustered -9.96 to -4.45) |

**R and T apart**, for the chosen checkpoint (section 6), the start and the stock model at 256, from the same
per-query values (a rehearsal of the final test's reading on the tuning runs, with a table of cohorts made for
it; section 12):

| Arm | R, Chronicle's 46 queries in 18 clusters (baseline 25.74) | T, Haystack's 170 in 35 clusters (baseline 49.43) |
|---|---|---|
| LK-s1 at 256 | +27.50 (+19.73 to +35.07; clustered +20.46 to +35.01) | +6.47 (+3.09 to +9.87; clustered +3.47 to +9.88) |
| LK-s1 at 128 | +25.70 (+17.10 to +34.07; clustered +17.30 to +32.65) | +6.27 (+2.93 to +9.72; clustered +3.21 to +10.51) |
| LK-s1 at 768 | +28.02 (+20.31 to +35.57; clustered +20.56 to +35.52) | +8.82 (+5.48 to +12.25; clustered +5.63 to +12.97) |
| the start at 256 | +7.12 (+1.50 to +12.75; clustered +1.26 to +15.95) | +0.78 (-2.28 to +3.91; clustered -1.64 to +3.72) |
| stock at 256 | +1.77 (-1.96 to +5.45; clustered -0.43 to +4.48) | -4.42 (-6.54 to -2.35; clustered -6.35 to -2.21) |

**What the tables say [R], and no more:**

- **Conditions.** Each of the six models holds the three conditions at 256 on the whole corpus, on both
  intervals. At 128 LK and LK128 hold them; K does not hold the confirming one (S recall@10 −1.89 and −1.64, lower
  ends −4.18 and −3.94).
- **R+T nDCG@10** (the baseline, the stock model at 768, has 44.38). At 256: K 52.9 (+8.6, both seeds), LK 55.3
  and 55.0 (+10.9, +10.6), LK128 54.5 and 54.1 (+10.1, +9.7); on the same pool the start has 46.5 (+2.13, −0.56 to
  +4.91) and the stock model at 256 has 41.3 (−3.10). At 128: K +8.4 and +8.3, LK +10.4 and +10.6, LK128 +10.5
  and +10.3; the start −0.36, the stock model at 128 −11.59. A trained model's interval is about ±3.3 points.
- **Where the gain is.** A little more than half of the chosen checkpoint's pooled gain at 256 (5.9 of 10.9
  points) comes from Chronicle's 46 real queries (+27.5, from a baseline of 25.7), the rest from Haystack's 170
  (+6.5). R is also the slice most open to the selection's stated weakness (section 8: a tuning query's family
  may have sessions in the training data, and training text may be later than the query); the final test's
  queries are later than every training record.
- **Seeds and recipes.** The two seeds of a recipe differ at 256 by 0.02 (K), 0.37 (LK) and 0.38 (LK128) points on
  the whole corpus and by 0.4 to 0.95 on the reserved run. LK's mean is 2.2 above K's and 0.84 above LK128's. No
  interval between two recipes was computed: LK's lead over LK128 is of the size of the seeds' spread.
- **The written slice (no grade).** S recall@10 at 256 (baseline 68.7): LK 80.8 and 80.9 (+12.1, +12.2), LK128
  +11.8 and +12.1, K 71.7 (+3.0), the start 68.0 (−0.66). What was measured: on S the passage a query was written
  from is recovered 12 points more often than by the baseline with the label term, and 3 points more often
  without it (K, which recovers targets too); no more than that is shown (section 8).
- **The guard.** H nDCG@10 at 256: +16.7 to +18.4 for the six (the start: +13.9), over the 143 of 170 scored
  queries that have a value; with the 27 others as zero for every arm, +14.0 to +15.5.
- **The reserved run.** At 256 each model's difference is 0.3 to 1.0 below its whole-corpus one (LK: +10.66 and
  +9.72); the start's, which trained on nothing here, is 0.4 below (+1.71). At 128 LK is 1.5 to 1.6 below and
  LK128 1.1 to 1.2 (the start 1.1); K is within 0.2.
- **The shares (A5)**, from the whole-corpus run. Of a query's relevant sessions of the reserved corpus, LK's top
  ten at 256 holds 6.0 and 5.9 points more than the baseline's (seed 1: +2.21 to +9.90; clustered +1.17 to
  +10.06; 200 queries have such a session); of its other relevant sessions, 9.9 and 10.2 more (213 queries). The
  start: −1.0 and +3.7. The gain is larger where a session's family has training sessions, and it is there where
  the family has none; K's gain on reserved sessions (+3.6, +3.8) has an interval that reaches zero, and so has
  LK128's clustered interval.

## 6. The choice

All three recipes are eligible **[R]** (`student_rule.py choose`): both seeds of each hold the three conditions
at 256 on the whole corpus on the interval over single queries, which is the benchmark's rule (the clustered
interval gives the same answers), and each recipe's mean primary difference at 256 on the reserved run is far
above −1.0.

**The recipes**

| Recipe | Eligible | Mean primary difference at 256, whole corpus | The same on the reserved run | Why not |
|---|---|---:|---:|---|
| K | yes | +8.57 | +7.83 |  |
| LK | yes | +10.76 | +10.19 |  |
| LK128 | yes | +9.92 | +9.33 |  |

**LK is chosen, and of it the seed-1 checkpoint**, as fixed before any run (plan 5): the eligible recipe with the
largest mean over its seeds of the primary difference at 256 on the whole corpus. The choice was recorded once,
at 2026-12-05T22:11:08Z, in `student/choice.json`, with every file of the delivered directory of `train/LK-s1`
(made at 19:07:53Z, before the first of its vectors):

- the directory's identity (one digest over its twelve files' paths and SHA-256):
  `2e08b0ba9f302fb15ba3e9ccdaf62a9fe25493b9eb431114e599bca943aa87e5`;
- the weights, `model.safetensors` (1,084,061,440 bytes), SHA-256:
  `efe7fae94a54449c484a1fba1378dddbc20a07c7a7f20f236034426024243ed2`.

| File of the delivered directory | SHA-256 |
|---|---|
| `1_Pooling/config.json` | `8759bdf7c77efc7df7723f64856a593c8943b71ee38baf2a88771fbaf78438f9` |
| `2_Normalize/config.json` | `cdb09dfca347a56aa2d691744e38d5ad3c7cbc2834e7181272b9a15328b82524` |
| `README.md` | `b677a0ee2818c36f091b65fd3d9b4baea9f04d53b02b49cae916c74bf9682037` |
| `chat_template.jinja` | `4b852efc0b9960283e735363331e6f325b33bc74bdbaa076f595bc4e9b94d85e` |
| `config.json` | `dc3038cd0b57c581bde20e880d14cebd3d84619b9b43b8e4a3e6212a4496372f` |
| `config_sentence_transformers.json` | `501a9189176eceff82446f1fc35918dd5815b6bb43a90a2202de7e6a6a5031bd` |
| `model.safetensors` | `efe7fae94a54449c484a1fba1378dddbc20a07c7a7f20f236034426024243ed2` |
| `modules.json` | `3d02572a0455b832de67fb8e63a54981bc7e8b46e337c95e917bd8122a533bfd` |
| `processor_config.json` | `168f6a08522f3ce5dea596d94d003af2fd691742d4f41fe1f9d8cce76bfbf69c` |
| `sentence_bert_config.json` | `7bd080ab92d1823e1c7a3bb692483f502fa7193a28ccc13ac0b87881de7ff73c` |
| `tokenizer.json` | `4d777ef5bdc1aa36227abdfb77c3e49e7b9c892d16e1b6bda41c393504828be4` |
| `tokenizer_config.json` | `97cfb68d701e3b066358971defdbefd78e7797d89f9e2dad3bed9415f71603d6` |

- **At 128** the same checkpoint is reported, not chosen: +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) on
  R+T, +7.88 on S, +21.04 on H; the three conditions hold.
- **What the choice is not**: a finding that LK is better than LK128. Their means differ by 0.84 points, the seeds
  of either by 0.4, and either's interval against the baseline is ±3.4. The rule takes the largest mean; the plan
  expected LK **[I]** (its section 4).
- `final_prepare.py` goes on only while every file of that directory has the recorded SHA-256.

## 7. Queries whose text a training passage holds (A2)

Counted before any run (`student_audit.py queries`; folded: case folded, white space runs made one space) **[R]**.
Nothing is removed for it: the rule's figure is over all scored queries with a value. Pairs without a grade: none
(section 9).

**Training passages that hold the text of a query (A2)**

| Words of the query | Query texts | Texts that a training passage holds | Passages that hold one |
|---|---:|---:|---:|
| 1 | 4 | 3 | 39566 |
| 2 | 16 | 4 | 650 |
| 3 | 10 | 2 | 442 |
| 4 to 5 | 17 | 4 | 315 |
| 6 to 9 | 26 | 1 | 5 |
| 10 and more | 150 | 2 | 1 |
| all | 223 | 16 | 40874 |

Scored queries whose text a training passage holds: R 6 of 46, T 8 of 170, H 8 of 170.

**R+T nDCG@10 on the whole corpus without the 14 scored queries whose text a training passage holds (A2): difference
to eg2-768**

| Model | 256: all scored queries (the rule's figure) | 256: without them | 256: those alone | 128: all scored queries | 128: without them | 128: those alone |
|---|---|---|---|---|---|---|
| K-s1 | +8.55 (+5.38 to +11.84; clustered +5.80 to +11.80) | +7.17 (+4.21 to +10.26; clustered +4.71 to +10.25) | +28.59 (+9.60 to +47.73; clustered +7.20 to +50.86) | +8.42 (+5.23 to +11.81; clustered +5.20 to +12.45) | +6.88 (+3.77 to +10.09; clustered +3.96 to +10.84) | +30.58 (+11.64 to +49.53; clustered +9.14 to +51.27) |
| K-s2 | +8.58 (+5.40 to +11.88; clustered +5.58 to +12.17) | +7.09 (+4.13 to +10.22; clustered +4.36 to +10.51) | +29.99 (+10.64 to +49.38; clustered +7.97 to +52.45) | +8.34 (+5.23 to +11.68; clustered +4.99 to +12.46) | +6.83 (+3.80 to +9.97; clustered +3.80 to +10.82) | +30.10 (+11.17 to +49.31; clustered +8.93 to +51.17) |
| LK-s1 | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) | +9.33 (+6.13 to +12.65; clustered +5.99 to +13.56) | +34.22 (+16.87 to +51.37; clustered +14.26 to +53.14) | +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) | +8.45 (+5.15 to +11.81; clustered +4.75 to +13.13) | +38.67 (+22.04 to +56.12; clustered +20.30 to +55.82) |
| LK-s2 | +10.58 (+7.17 to +14.07; clustered +6.80 to +15.33) | +8.77 (+5.55 to +12.07; clustered +5.52 to +12.99) | +36.70 (+18.51 to +54.35; clustered +13.17 to +58.35) | +10.60 (+7.20 to +14.11; clustered +6.44 to +15.73) | +8.60 (+5.25 to +12.05; clustered +4.86 to +13.19) | +39.33 (+23.67 to +55.77; clustered +20.34 to +57.24) |
| LK128-s1 | +10.11 (+6.83 to +13.48; clustered +6.38 to +14.59) | +8.38 (+5.24 to +11.61; clustered +5.16 to +12.39) | +35.13 (+18.32 to +51.95; clustered +14.36 to +54.30) | +10.45 (+7.19 to +13.87; clustered +6.55 to +15.41) | +8.43 (+5.17 to +11.75; clustered +5.09 to +12.78) | +39.56 (+23.68 to +56.20; clustered +21.98 to +56.44) |
| LK128-s2 | +9.73 (+6.36 to +13.18; clustered +5.77 to +14.56) | +7.70 (+4.57 to +10.96; clustered +4.40 to +11.90) | +39.02 (+21.79 to +55.45; clustered +16.88 to +58.31) | +10.28 (+6.92 to +13.77; clustered +6.36 to +15.23) | +8.32 (+5.00 to +11.73; clustered +4.79 to +12.70) | +38.66 (+23.50 to +54.44; clustered +20.04 to +55.78) |
| student | +2.13 (-0.56 to +4.91; clustered -0.06 to +4.80) | +0.80 (-1.95 to +3.59; clustered -1.37 to +3.53) | +21.26 (+12.27 to +31.01; clustered +11.38 to +35.12) | -0.36 (-3.19 to +2.50; clustered -3.23 to +2.91) | -1.81 (-4.69 to +1.09; clustered -4.51 to +1.51) | +20.56 (+11.20 to +30.04; clustered +11.03 to +33.70) |
| eg2 | -3.10 (-5.00 to -1.28; clustered -4.91 to -1.02) | -3.37 (-5.34 to -1.39; clustered -5.24 to -1.23) | +0.81 (-4.41 to +5.80; clustered -4.24 to +5.63) | -11.59 (-14.20 to -9.04; clustered -14.13 to -8.91) | -12.10 (-14.79 to -9.36; clustered -14.49 to -9.31) | -4.18 (-14.95 to +4.91; clustered -14.39 to +3.88) |

Without them: 202 queries with a value in 47 clusters; those alone: 14 in 9.

- **Which queries.** 16 of the 223 query texts of R, T and H are held by a training passage; 13 of the 16 have one
  to five words, and three one-word queries are held by 39,566 passages. Of the 150 texts of ten words or more, 2
  are held, by 1 passage. They make 14 of the 216 scored queries of R and T (6 of R, 8 of T) in 9 clusters.
- **Without them** the primary difference at 256 is 1.4 to 2.0 points lower for every trained model (the chosen
  checkpoint: +9.33, +6.13 to +12.65; clustered +5.99 to +13.56) and **1.3 lower for the start, which trained on
  none of these passages** (from +2.13 to +0.80). On the 14 alone the start gains +21.3 and the trained models
  +28.6 to +39.0, with intervals from +7 to +58. These are the short queries, where a student differs most from
  the stock model whatever it was trained on **[I]**: the figure without them is to be read against the start's
  own and is not the size of a leak.
- **Against the start**: the six models lead it by 6.3 to 8.5 points on the 202 other queries and by 7.3 to 17.8
  on the 14 (14 queries; no interval of that lead was computed).
- Every model holds the primary condition without the 14 as well (lower ends at 256: +4.1 and above on both
  intervals).

## 8. What these figures are, and what they are not

- **A selection, not a claim (A11).** The tuning split chose among three recipes; the figures of the chosen one
  are the best of what was tried on these queries and overstate it. The claim is the final test's alone: on queries
  that none of these figures rests on (the held-out rows among them were parsed in memory, as section 4 says),
  with the rule's conditions read on the interval that resamples clusters.
- **Offline (A10).** Every figure is offline, on the benchmark's sample of the archive, by exact cosine search,
  with Haystack's queries carried to Chronicle's corpus. It is not the deployed search: there the index is
  approximate and the vectors are a served model's. A rollout still needs an identity for weights that have no
  repository, the index's approximation measured, and the served vectors compared (the serving check of stage 3).
- **One judge (A6).** Every grade of R, T and H in the rule's figures is one local model's, the model that also
  wrote the training queries and slice S. A student trained on that writer's queries may have moved towards this
  judge and not towards better search; from one judge's grades the two cannot be told apart. Two judges of other
  families are being added (section 9); this unit's models are not graded by them yet.
- **The written slice.** S uses no grade, and its queries are the training queries' writer's under another prompt.
  A gain on S says that the student finds the passages this writer writes queries from; that K gains there too is
  expected for the same reason (what K does not learn is which passage a query was written from).
- **Queries with a value (A7).** Every pair of every arm's top lists in R, T and H had a grade before a figure
  was read: 25,390 pairs of the whole-corpus run and 24,727 of the reserved run, 37 arms each, one pair after a
  second request (section 9). A scored query with nothing relevant in the pool has no nDCG@10 and is outside the
  rule's figure, as in the benchmark; how many there are, and the figure that counts them as zero for every arm,
  stand beside. It is not claimed that leaving them out is the stricter reading.
- **The reserved run (A5)** ranks among the corpus's sessions of families none of whose sessions was trained on:
  1,532 of the 3,953 sessions (645,883 pieces) of two kinds, 1,324 sessions (551,725 pieces) of the 87 reserved
  families and 208 (94,158) of other families that have no training session; 2,415 sessions (1,212,228 pieces) are
  of families with one, and 6 have no transcript on this host. It scores R 45 of 54, T 170, H 170 (Haystack's
  records, the same as in the whole run) and the 418 queries of S whose passage is of a reserved session. It is a
  restricted ranking: neither unseen text (section 2) nor the mixed search of production (the whole corpus is).
- **The guard.** That G holds says only that no loss was detected: an interval that reaches zero is not parity.
- **Few clusters.** The 216 queries of R and T with a value come from 48 families of asking sessions; both
  intervals stand in every table, and the final test's rule reads the clustered one.
- **Limits carried from the plan.** Rule (b) removes the session that asked a benchmark query, not the sub-agent
  sessions of its family (it bears on the selection only; the final test's queries are later than every training
  record). Never seen in training and embedded in production: Haystack's short chunks, Manure's metadata,
  Blabber's messages, Historian's episodes, texts with a placeholder.

## 9. The judges

- **The rule's judge [R].** Qwen3-30B-A3B-Instruct-2507, local, vLLM 0.32.0, temperature 0, at most 96 tokens
  an answer, the benchmark's prompt (`1e4258799821a5e1`). Its store, a view of the unit's own under
  `student/judges/`, began as a copy of the benchmark's 20,408 grades and holds 39,264 pairs: 6,459 new of the
  whole-corpus run (25,390 pooled pairs of 37 arms: R 3,680, T 14,164, H 7,546) and 12,397 new of the reserved
  run (24,727 pooled: R 3,565, T 13,616, H 7,546).
- **One answer without a grade (A7; plan 12.7) [R].** Of the 18,856 new answers one held no grade (258
  characters, no "GRADE"). `student_rule.py graded` stopped both runs before any measure. The coordinator then
  amended A7, **before the value of any arm was read, and not blind** (plan 12.7, 21:53 UTC): such a pair is
  asked again, at most twice, with the same prompt, options and sampling; if it still has no grade, every figure
  is given under each of the four grades and a condition holds only under all four. Not blind: **it was known
  which arms the pair touches and by how much a value could move**, from a comparison that printed counts and
  spreads and no figure of an arm (measures in scratch copies under each grade, of which only "differs or not,
  and how far" was printed; scratch figures existed at 21:42 and 21:46, the regular measures from 22:04). In the
  whole-corpus run the pair (one scored query of T) is in six top lists, all LK or LK128 at 768 or 512, and no
  value at 256 or 128 depends on it; in the reserved run it is in 13 top lists, among them LK and LK128 at 256
  (both seeds) and LK128 seed 1 at 128, where the primary difference moves by at most 0.04 points with the grade.
  **The first further request gave an answer with a grade (3)** (`student_regrade.py again`; 21:57 UTC). The
  answer without a grade is kept in the store, whose readers take a pair's last answer. The envelope over the
  four grades was not needed. **Pairs without a grade in every table of this report: none.**
- **The same pairs in two stores [R].** The benchmark's own store grew meanwhile by another unit's run (20,445
  pairs); nothing is merged. Of the 20,417 pairs in both stores all 20,417 have the same grade; 9 of them each
  store graded for itself, and those 9 agree (`student_judge.py same`, 21:58 UTC).
- **Two more judges** were decided by the owner on 2026-12-05 (`Qwen/Qwen3.8-27B` and
  `mistralai/Mistral-Small-4-119B-2603`, local); another unit made the harness run them and graded the
  benchmark's 13 arms. When this report was written this unit's six models were not graded by them: the columns
  below say so and are left as they were. Since then that unit graded this unit's two tuning runs, frozen at 37
  lists a slice, by both further judges; the figures by the three judges are in its document
  ([benchmark-second-judges.md](benchmark-second-judges.md), section 10). The choice was made by the first
  judge's grades and is not read again. For the final test the owner decided on 2026-12-06 that the rule must
  hold by the first judge's grades and by those of the judge of another family (section 12; plan 12.8). Pairs
  without a grade in the tables below: none.

**256 dimensions, whole corpus, by judge: R+T nDCG@10 and H nDCG@10 (difference to eg2-768, 95 % interval), and the
conditions**

| Model | Qwen3-30B-A3B (the rule's): R+T | Qwen3-30B-A3B (the rule's): H | Qwen3-30B-A3B (the rule's): P, C, G | Qwen3.8-27B: R+T | Qwen3.8-27B: H | Qwen3.8-27B: P, C, G | Mistral-Small-4-119B: R+T | Mistral-Small-4-119B: H | Mistral-Small-4-119B: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.55 (+5.38 to +11.84) | +16.68 (+12.10 to +21.36) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| K-s2 | +8.58 (+5.40 to +11.88) | +17.99 (+13.27 to +22.85) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s1 | +10.95 (+7.63 to +14.38) | +17.68 (+12.61 to +22.89) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s2 | +10.58 (+7.17 to +14.07) | +18.44 (+13.70 to +23.31) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s1 | +10.11 (+6.83 to +13.48) | +17.75 (+12.72 to +22.90) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s2 | +9.73 (+6.36 to +13.18) | +18.12 (+13.38 to +23.01) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| student | +2.13 (-0.56 to +4.91) | +13.93 (+9.25 to +18.86) | P yes C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| eg2 | -3.10 (-5.00 to -1.28) | -2.89 (-6.02 to +0.15) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |

**256 dimensions, reserved run, by judge: R+T nDCG@10 and H nDCG@10 (difference to eg2-768, 95 % interval), and the
conditions**

| Model | Qwen3-30B-A3B (the rule's): R+T | Qwen3-30B-A3B (the rule's): H | Qwen3-30B-A3B (the rule's): P, C, G | Qwen3.8-27B: R+T | Qwen3.8-27B: H | Qwen3.8-27B: P, C, G | Mistral-Small-4-119B: R+T | Mistral-Small-4-119B: H | Mistral-Small-4-119B: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.03 (+5.14 to +11.06) | +16.68 (+12.10 to +21.36) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| K-s2 | +7.62 (+4.66 to +10.72) | +17.99 (+13.27 to +22.85) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s1 | +10.66 (+7.41 to +14.03) | +17.68 (+12.61 to +22.89) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s2 | +9.72 (+6.37 to +13.17) | +18.44 (+13.70 to +23.31) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s1 | +9.63 (+6.40 to +12.94) | +17.75 (+12.72 to +22.90) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s2 | +9.03 (+5.71 to +12.49) | +18.12 (+13.38 to +23.01) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| student | +1.71 (-1.07 to +4.51) | +13.93 (+9.25 to +18.86) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| eg2 | -3.04 (-5.12 to -0.94) | -2.89 (-6.02 to +0.15) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |

**128 dimensions, whole corpus, by judge: R+T nDCG@10 and H nDCG@10 (difference to eg2-768, 95 % interval), and the
conditions**

| Model | Qwen3-30B-A3B (the rule's): R+T | Qwen3-30B-A3B (the rule's): H | Qwen3-30B-A3B (the rule's): P, C, G | Qwen3.8-27B: R+T | Qwen3.8-27B: H | Qwen3.8-27B: P, C, G | Mistral-Small-4-119B: R+T | Mistral-Small-4-119B: H | Mistral-Small-4-119B: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.42 (+5.23 to +11.81) | +19.55 (+14.45 to +24.66) | P yes C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| K-s2 | +8.34 (+5.23 to +11.68) | +19.82 (+14.69 to +25.05) | P yes C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s1 | +10.41 (+7.10 to +13.94) | +21.04 (+15.49 to +26.46) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s2 | +10.60 (+7.20 to +14.11) | +23.70 (+17.97 to +29.38) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s1 | +10.45 (+7.19 to +13.87) | +21.44 (+16.06 to +26.71) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s2 | +10.28 (+6.92 to +13.77) | +23.58 (+17.86 to +29.27) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| student | -0.36 (-3.19 to +2.50) | +17.58 (+12.19 to +23.03) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| eg2 | -11.59 (-14.20 to -9.04) | -0.95 (-5.19 to +3.39) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |

**128 dimensions, reserved run, by judge: R+T nDCG@10 and H nDCG@10 (difference to eg2-768, 95 % interval), and the
conditions**

| Model | Qwen3-30B-A3B (the rule's): R+T | Qwen3-30B-A3B (the rule's): H | Qwen3-30B-A3B (the rule's): P, C, G | Qwen3.8-27B: R+T | Qwen3.8-27B: H | Qwen3.8-27B: P, C, G | Mistral-Small-4-119B: R+T | Mistral-Small-4-119B: H | Mistral-Small-4-119B: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.23 (+5.07 to +11.50) | +19.55 (+14.45 to +24.66) | P yes C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| K-s2 | +8.53 (+5.47 to +11.73) | +19.82 (+14.69 to +25.05) | P yes C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s1 | +8.79 (+5.35 to +12.30) | +21.04 (+15.49 to +26.46) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK-s2 | +9.11 (+5.72 to +12.65) | +23.70 (+17.97 to +29.38) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s1 | +9.37 (+5.99 to +12.88) | +21.44 (+16.06 to +26.71) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| LK128-s2 | +9.13 (+5.77 to +12.62) | +23.58 (+17.86 to +29.27) | P yes C yes G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| student | -1.46 (-4.46 to +1.52) | +17.58 (+12.19 to +23.03) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |
| eg2 | -11.46 (-14.03 to -8.97) | -0.95 (-5.19 to +3.39) | P no C no G yes | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet | not graded yet |

## 10. The general screen (control 7.4)

The general screen of the neighbouring repository, 27 tasks of MTEB(eng, v2) of every type at the four widths
(`eval/mteb_multidim.py`, mteb 2.26.7, the benchmark's environment; 29 to 30 minutes a model on one GPU), a
reported figure without a threshold **[R]**. The start was screened again in the same environment and gives that
repository's own record of it to within 0.04 (at 256: 69.99, 62.37 and 40.45 here; 70.00, 62.39 and 40.49 there).

| Model | 256: mean over tasks; over types; retrieval | 128: the same | 768: the same |
|---|---|---|---|
| the start | 69.99; 62.37; 40.45 | 69.41; 62.00; 38.42 | 70.35; 62.72; 41.55 |
| **LK, seed 1 (chosen)** | 69.58; 62.09; 39.06 | 68.86; 61.61; 36.23 | 69.92; 62.41; 40.24 |
| K, seed 1 | 69.77; 62.19; 39.62 | 69.30; 61.89; 38.21 | 70.02; 62.42; 40.42 |
| LK128, seed 1 | 69.56; 62.07; 38.94 | 68.89; 61.63; 36.41 | 69.86; 62.37; 40.05 |

- **The chosen checkpoint against the start**: −0.41 over tasks, −0.28 over types and −1.39 on the five retrieval
  tasks at 256; −0.55, −0.39 and −2.19 at 128. By type at 256 the loss is in retrieval (−1.38) and similarity
  (−0.35); the other five types are within 0.16.
- **Tasks that fall by more than a point**: at 256 FiQA2018 −4.25, STS22.v2 −1.68, ArguAna −1.25 and
  CQADupstackGamingRetrieval −1.11; at 128 FiQA2018 −4.84, ArguAna −2.95, CQADupstackGamingRetrieval −2.54, BIOSSES
  −1.29 and STS22.v2 −1.20. No task rises by more than a point.
- **K keeps more of the start** (−0.22 over tasks at 256, −0.11 at 128; three tasks fall by over a point at 256,
  none at 128); LK128 is as LK. The two seed-1 checkpoints that were not chosen were screened because the screen
  started while the measures still ran and the choice was not read; the screen is no part of the choice.
- **What it says**: the screen measures a cost on public tasks and nothing else: after the domain stage the chosen
  checkpoint is about 1.4 points below the start on public retrieval tasks at 256 (2.2 at 128) and next to nothing
  elsewhere. The gain on the archive's own queries is not this screen's figure: it is the tuning split's
  (sections 5 and 8), a selection figure and no claim; whether it holds is the final test's question.
- **Its first start failed** after 72 seconds on four GPUs: that script does not turn off the cuDNN attention
  backend, which fails on this host's driver. It was started again through a wrapper that turns the backend off,
  as the harness's `embed.py` does (`student-env/without_cudnn_attention.py`); the script itself is unchanged.

## 11. What was cut, and the budget

**Nothing that the plan holds was cut**: six runs, both seeds of every recipe, the reserved run, the general
screen. Added beside the plan, and no arm: the start's agreement report (two GPU-minutes) and the screen of the two
seed-1 checkpoints that were not chosen.

**What did not go as planned [R]:**

- Five GPUs in the place of six for stage 2 (GPU 7 went to another unit at 17:53 UTC, GPU 2 was kept free): the
  sixth run waited an hour for a GPU and the scoring ended at 21:28 UTC, about 40 minutes later than six GPUs
  would have allowed **[I]**.
- One answer of the judge without a grade stopped the reading for 26 minutes (21:31 to 21:57 UTC), until the
  coordinator's ruling and the second request (section 9; plan 12.7).
- The general screen's first start failed (section 10).
- A corpus of the six models took 9.95 GPU-hours to embed (36 shards of about 1,000 seconds) where the plan had
  10.8; a run 1,625 steps and an hour where the plan had 1,800 steps and 67 minutes.

| Stage | GPU-hours |
|---|---:|
| Part A: toys and the writer's tests | 0.4 |
| Rehearsal of stage 1 on the trial corpus | 0.6 |
| Writer: 564,016 sources, second answers included | 2.1 |
| Teacher's vectors: 418,025 queries, 1,432,811 passages; the anchors | 6.6 |
| Controls: their vectors, the wrong computations, the zero run, the start's agreement report | 0.2 |
| Six training runs | 6.2 |
| Scoring: the corpus six times (9.95), the small tables, the rankings of both runs, the judge three times | 10.4 |
| General screen: four models | 2.0 |
| **Total** | **28.4** |

Counted as each job's wall seconds on its one GPU, the start of the environment included (`plan/b/budget.py`).
The plan's estimate was about 34 GPU-hours with the final test (1.5); the owner's frame is a day of seven GPUs.
Stage 0 took 15:10 to 15:57 UTC (no GPU), stage 1 16:08 to 18:05, stage 2 18:05 to 22:13.

## 12. What stage 3 does, and what it still needs

One run, by the coordinator's word, not before 2026-12-08T01:00:00Z (amended: 12.10) (plan 6 and 12; A3, A4, A6, A7,
A10, A11; 12.7 and 12.8, which say which command holds which sentence). Its launcher is one list of jobs
(`student-env/stage3_jobs.py`, run by `student-env/gpu_queue.py`); the operator starts it and commits nothing
between the manifest and the scoring (`student-env/README.md`). The steps:

1. A new scan of the transcripts with `--until 2026-12-08T01:00:00Z` (amended: 12.10), begun after that instant.
   `final_prepare.py queries` refuses a scan that began or ended before the window's end, that is incomplete or that
   has another limit, and takes everything of the transcripts from the scan's own outputs **[R]** (its tests).
2. `final_prepare.py queries`: the held-out queries and the queries of calls from 2026-12-05T01:00:00Z to the
   window's end; the campaign's own calls leave both cohorts before equal texts are made one (5 held-out queries
   leave with them, 1 of Chronicle and 4 of Haystack; plan 12.2); a query equal to a tuning query, a query of S
   or a written training query is dropped and counted (A3). An exclusion table that is not there, or that holds
   another number of lines than its record says, is a refusal.
3. `final_prepare.py draw` and `write`: S2 (3,000 pieces of the corpus, seed 20261207) and S2r (3,000 of the
   reserved corpus, seed 20261208), slice S's prompt and filters; S2r is a table of its own in the reserved run
   (`student_runs.py reserved` lays out its R, T and H), written after S2, whose queries it may not repeat.
   Checked on the real corpus without reading a held-out query **[R]**: slice S's draw is found again from its
   seed (1,500 of 1,559,801 pieces of 400 bytes or more, all 1,219 written queries among them); 546,650 such pieces
   are of the reserved corpus; S2 and S2r share no piece with S or with each other; 1,089 of S2's 3,000 pieces
   are of the reserved corpus.
4. `student_audit.py queries` on the final run (A2), then `final_prepare.py manifest`, before anything is
   embedded, ranked or graded: a fixed list of what the run consists of, every member required and held by its
   SHA-256 (plan 12.8); the verdict is withheld if identity cannot be shown.
5. The arms (none added, none left out): the stock model at 768 (baseline) and 256; the chosen checkpoint at 768,
   256 and 128; the October student at 256; the two-stage arm; the teacher; the random control. The harness
   ranks every width of their models (seventeen lists a slice); a run must hold those lists and no other. Whole
   corpus and reserved run.
6. **Three judges grade the pools** (the owner's decision of 2026-12-06T00:37:36Z; plan 12.8), each into a store
   of its own: the first judge; the judge of another family (`Mistral-Small-4-119B-2603`), one sequence at a time;
   the judge beside (`Qwen3.8-27B`). A grading is appended to a store whole, with its record; a pair without a
   grade is asked again at most twice, ever, for each judge by itself (plan 12.7).
7. `student_rule.py final`, once: it reads the manifest and computes it again; it admits a judge's store only if
   the store's own log accounts for every answer of a pooled pair; it scores the nine arms by each judge's grades
   alone (the rule's conditions on the interval that resamples clusters, the interval over single queries beside;
   Chronicle's and Haystack's queries apart, the two cohorts apart; the primary figure once over all scored
   queries and once without the queries a training passage holds, A2). It names the outcome of the rule for each
   judge at 256 and at 128 (the conditions hold; a loss is shown; not shown either way; withheld) and the
   verdict of each width: **proposed only if the conditions hold by the first judge's grades and by those of the
   judge of another family**; the third judge's outcome stands beside. The result is `student/final/final.json`;
   `student_final_tables.py` prints its tables.
8. The serving check (A10; `student_serving.py`): the chosen directory served by the campaign's model server
   under an identity made for the check, unit U2's 303 public texts with six long texts and six texts with a
   placeholder, at 768, 256 and 128, against the harness's vectors; a reported figure without a threshold.

**Rehearsed on 2026-12-06** ([student-rehearsals.md](student-rehearsals.md); no held-out query was embedded,
ranked, graded or printed, and rehearsal d's lookup of clusters parsed the held-out rows in memory, as it says):
the queries from a scan of made-up transcripts against the real export and exclusion tables; the written slices
with a stub in the writer's place and a stop between a slice's table and its record; the launcher's whole list of
jobs on made-up queries, with the writer, the four models and the three judges on GPUs, to a result and its
tables; the scoring on the tuning split's frozen runs through copies of the three judges' stores, with its
refusals, a pair without a grade and a slice without a value; the serving check on the public texts. Section 5's
figures of R and T apart were made in stage 2 by a dry run of the final reading on the tuning runs; the rehearsal
on the frozen runs gives them again to the printed digit **[R]** (its result is a rehearsal's, `rehearsal.json`
in a scratch copy, which the final test never reads). Not rehearsed: the scan of the real transcripts (it reads
the window's calls), the three judges' existing stores as the targets of a grading, and the final test's own
queries.

## 13. Evidence

Private, under the unit's directory `student/` beside the benchmark's data (mode 0700; no text leaves it):

- `scans/`, `chronicle/` (the list, the export, `kept.json`): stage 0.
- `train/pool/`, `train/queries/`, `train/fq/`, `train/corpus/` (the builder's file and manifest), `train/check.json`
  (A8), `train/tokcache_verify.json` and `train/control-tokens.json` (7.1), `train/teacher.f16.npy`,
  `train/anchors.f16.npy`, `train/audit/` (lines, records).
- `train/zero/control-zero.json` (A9 (i)); `runs/train/control/` (`sample.json`, `faults.json`, `report.json`: A9
  (ii) to (iv) and the wrong computations).
- `train/<recipe>-s<seed>/`: `args.json`, `train_log.jsonl`, `agreement.json`, `control-run.json` (7.3), `model/`,
  `delivered/`, `delivered.json`; `train/start-agreement/agreement.json`.
- `runs/tuning/` (the unit's copy of the benchmark's tuning run, with the six models' vectors and rankings; the
  benchmark's own directory is not written), `runs/tuning-reserved/`, `runs/tuning/results/audit-queries.json`.
- `judges/<key of the first judge>/`: its store, and for each run `graded.json`, `results/metrics.json`,
  `results/per-query.jsonl`, `results/student.json` (what the tables are printed from); `choice.json`.
- `screen/` (7.4); `logs/` (a log and a status file a job; `stage2-queue.status`); `plan/b/` (scratch scripts).

In the repository, branch `agent/em-b3`: `scripts/embedding-benchmark/student_*.py` and `final_prepare.py` with
their tests (165 pass: `python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'`; one more
needs the harness's environment and passes there), and `student-env/`, the launchers as they ran. The whole suite
runs in the harness's environment (the benchmark's `env/python.sh quality` with the same arguments); under plain
`python3` that one case is skipped, because the function it tests imports numpy
(`test_student_runs.Reserved.test_the_reserved_run_s_synthetic_vectors_are_the_rows_its_table_kept`). The trainer
is the neighbouring embedding repository's, at its local branch `b3-domain-stage` (one commit, `1461738`, not
pushed).
