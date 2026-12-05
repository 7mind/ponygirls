# The benchmark of the services' own search: results on the tuning split

Unit B1 of the campaign "embedding models", part B. Run on 2026-12-05 (UTC). Aggregates only: no query, no piece,
no record, no id. The per-query figures, the pools, the grades, the vectors and the logs are private, in the
benchmark's data directory under `runs/tuning/` and `judge/`. The dataset is described in
[benchmark-dataset.md](benchmark-dataset.md); the scripts are in `scripts/embedding-benchmark/`.

The held-out queries were not used in any stage: `prepare_run.py` parses the table of queries, keeps the lines whose
split is "tuning", and nothing of the others reaches a run (no table, ranking or pool holds one).

Revised after an independent review (section 7, point 1): the ideal ranking of a query now includes the control's
pieces, every table was measured again, and several sentences were corrected to what the tables show.

All figures are points of a 0 to 100 scale. A difference is to **eg2-768** (EmbeddingGemma 2, stock, 768 dimensions:
what production serves) over the same queries, with the 95 % interval of a paired bootstrap over queries (10,000
resamples, seed 20261205). Marks: **[R]** run for this document; **[D]** a definition this unit made where the
method left the case open (section 7).

## 1. What the rule yields

- **Among the widths: nothing.** No shorter vector of the stock model meets the rule. 512 dimensions lose 0.76
  points of graded nDCG@10 on the real queries (interval −2.03 to +0.44: the lower end is 0.03 beyond the bound of
  −2.0), lose 1.72 points of recall@10 on the synthetic slice (the bound is −1.0), and fail the guard on Haystack.
  256 dimensions lose 3.07 and 4.02 points, 128 dimensions 11.86 and 18.70.
- **Among the two-stage arms: eg2-256>768**, the index over the 256-dimension prefix with the final ranking by the
  stored 768-dimension vector. It differs from 768 by −0.01 points on the real queries (interval −0.11 to +0.06) and
  by −0.08 on the synthetic slice, and keeps 99.6 to 100 % of the 768 top 10.
- **eg2-128>768** (index over the 128 prefix) holds on the real queries (−0.80, interval −1.70 to +0.07) and fails on
  the synthetic slice (−1.97, interval −3.04 to −0.98): the primary and the confirming measure disagree for it. The
  rule says that it then yields nothing; read per arm **[D]**, the cheapest arm for which all three hold is still
  eg2-256>768. Read as "any disagreement voids the family", the two-stage family yields nothing. Both figures are in
  section 3.
- **eg2-128>256** (stored 256, index over 128) fails as 256 itself does (−2.92 on the real queries, −5.25 on the
  synthetic slice). Against eg2-256 directly, the index over 128 makes no visible difference on the real queries
  (+0.15, interval −0.31 to +0.66) and costs a further 1.23 points of recall@10 on the synthetic slice (interval
  −2.05 to −0.49): there the index adds to the loss of storing 256.
- **What the primary slice is.** It pools Chronicle's own queries (R, 46) with Haystack's queries run on Chronicle's
  passages (T, 170); the rule pooled them before any score. The two differ for some arms (section 4): on R alone no
  loss of 256 dimensions is visible (+2.07, interval −1.86 to +5.94) and the student's gain is larger; the loss of
  256 dimensions is carried by T (−4.47) and by the synthetic slice.

Not part of the rule, and stated because the instruction on the October student was "comparison only": the student
is above the stock model at 768 and at 512 on the real queries (+3.33, interval +0.80 to +5.92; +2.98, interval
+0.25 to +5.78) and not distinguishable from it at 256 (+2.25, interval −0.55 to +5.14) and at 128 (−0.29, interval
−3.23 to +2.69); it loses 8.20 points at 128 on the synthetic slice. The reference model
(Qwen3-Embedding-8B, 4,096 dimensions) is 14.60 points above the stock model on the real queries.

## 2. What was run

| Slice | Queries | Corpus | Candidates of a query | Measure |
|---|---|---|---|---|
| R | Chronicle's real queries, tuning | 3,953 sessions, 1,858,117 pieces | time and family rule, the call's filters | graded |
| T | Haystack's real queries, tuning | the same | time and family rule | graded |
| S | synthetic queries | the same | every session | target in the top 10 |
| H | Haystack's real queries, tuning | 602 records, 4,300 chunks | created before the call, the call's filters | graded |

| Slice | Queries of the slice | Left out: fewer than 20 candidates | Left out: an ungraded pair | Scored | Without nDCG | Without recall | Places in top lists | Pairs | Ungraded pairs |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| R | 54 | 8 | 0 | 46 | 0 | 2 | 5980 | 2388 | 0 |
| T | 170 | 0 | 0 | 170 | 0 | 1 | 22100 | 10003 | 0 |
| H | 170 | 0 | 0 | 170 | 27 | 91 | 22100 | 6512 | 0 |

- R: 8 of the 54 queries have fewer than 20 candidate sessions once the call's project and time filters hold and
  are left out (they stay in the dataset). T and H lose none.
- S: 1,500 pieces were drawn (seed 20261205) from the 1,559,801 pieces of at least 400 bytes; 1,219 queries were
  kept. The first attempt copied more than three consecutive words of its passage for 353 pieces; the second attempt
  for 281 of those, which were dropped. No answer was empty. 69 of the kept queries have fewer than 6 or more than 14
  words (the prompt asks for 6 to 14; the method drops for copying and emptiness only): median 8 words.
- A query "without nDCG" has nothing above grade 0 in its pool, one "without recall" nothing of grade 2 or 3; they
  are left out of that measure for every arm **[D]** (section 5 gives the same figures with them counted as 0).
- Pairs. The tuning pool holds 18,903 pairs of a query and a piece (R 2,388, T 10,003, H 6,512), which fill 50,180
  places of top lists; each pair has a grade. The store of grades holds 20,408: these and 1,505 that only the smoke
  run pooled. Before the reference model's lists existed the pool held 16,618 pairs, of which 16,470 needed a new
  grade (148 had one from the smoke run); the reference added 2,285 pairs, of which 2,277 needed a new grade. The
  judge's answer parsed for every pair it was asked (20,408 of 20,408).

Arms **[R]**: `eg2-N`, the stock model cut to its leading N components and normalised; `eg2-A>B`, the 1,000 nearest
candidate pieces by the A prefix ranked again by the B prefix; `student-N`, the October student, the same cut;
`reference-full`, Qwen3-Embedding-8B at 4,096 dimensions with an instruction before the query; `random`, ten
candidates in a seeded random order. Search is exact cosine over every candidate piece; a session's (record's) score
is its best piece's; production's prompts for the stock model and the student.

## 3. Results

**Primary: slices R and T together, graded (216 queries for nDCG@10, 213 for recall@10)**

| Arm | nDCG@10 | difference (95 % interval) | recall@10 | difference (95 % interval) |
|---|---:|---:|---:|---:|
| eg2-768 | 45.75 | +0.00 (+0.00 to +0.00) | 44.70 | +0.00 (+0.00 to +0.00) |
| eg2-512 | 44.98 | -0.76 (-2.03 to +0.44) | 43.24 | -1.46 (-3.17 to +0.19) |
| eg2-256 | 42.67 | -3.07 (-5.04 to -1.18) | 41.33 | -3.37 (-5.98 to -0.82) |
| eg2-128 | 33.89 | -11.86 (-14.51 to -9.24) | 31.56 | -13.14 (-16.43 to -9.89) |
| eg2-256>768 | 45.73 | -0.01 (-0.11 to +0.06) | 44.64 | -0.06 (-0.25 to +0.09) |
| eg2-128>768 | 44.95 | -0.80 (-1.70 to +0.07) | 43.65 | -1.05 (-2.84 to +0.71) |
| eg2-128>256 | 42.82 | -2.92 (-4.81 to -1.06) | 41.30 | -3.40 (-5.98 to -0.91) |
| student-768 | 49.08 | +3.33 (+0.80 to +5.92) | 47.33 | +2.63 (-0.81 to +6.04) |
| student-512 | 48.72 | +2.98 (+0.25 to +5.78) | 46.88 | +2.18 (-1.41 to +5.74) |
| student-256 | 48.00 | +2.25 (-0.55 to +5.14) | 46.79 | +2.08 (-1.80 to +6.02) |
| student-128 | 45.45 | -0.29 (-3.23 to +2.69) | 44.16 | -0.54 (-4.18 to +3.06) |
| reference-full | 60.35 | +14.60 (+10.96 to +18.18) | 59.84 | +15.14 (+10.58 to +19.71) |
| random | 5.70 | -40.05 (-43.80 to -36.30) | 5.21 | -39.49 (-43.93 to -34.97) |
| baseline against itself | 45.75 | +0.00 (+0.00 to +0.00) | 44.70 | +0.00 (+0.00 to +0.00) |

**Confirming: slice S, without labels (1,219 queries)**

| Arm | recall@10 of the target | difference (95 % interval) | MRR@10 | difference (95 % interval) |
|---|---:|---:|---:|---:|
| eg2-768 | 68.66 | +0.00 (+0.00 to +0.00) | 45.80 | +0.00 (+0.00 to +0.00) |
| eg2-512 | 66.94 | -1.72 (-2.87 to -0.66) | 44.70 | -1.10 (-1.93 to -0.33) |
| eg2-256 | 64.64 | -4.02 (-5.66 to -2.38) | 41.03 | -4.77 (-6.10 to -3.45) |
| eg2-128 | 49.96 | -18.70 (-21.25 to -16.24) | 28.53 | -17.27 (-19.23 to -15.36) |
| eg2-256>768 | 68.58 | -0.08 (-0.25 to +0.00) | 45.79 | -0.01 (-0.05 to +0.01) |
| eg2-128>768 | 66.69 | -1.97 (-3.04 to -0.98) | 44.96 | -0.84 (-1.40 to -0.35) |
| eg2-128>256 | 63.41 | -5.25 (-7.05 to -3.53) | 40.77 | -5.03 (-6.38 to -3.68) |
| student-768 | 71.04 | +2.38 (+0.25 to +4.59) | 48.12 | +2.32 (+0.49 to +4.08) |
| student-512 | 69.57 | +0.90 (-1.23 to +3.04) | 46.93 | +1.13 (-0.72 to +2.90) |
| student-256 | 68.01 | -0.66 (-2.95 to +1.56) | 44.94 | -0.86 (-2.75 to +1.02) |
| student-128 | 60.46 | -8.20 (-10.66 to -5.82) | 37.79 | -8.02 (-10.05 to -6.03) |
| reference-full | 73.26 | +4.59 (+2.13 to +7.05) | 50.06 | +4.26 (+2.12 to +6.46) |
| random | 0.49 | -68.17 (-70.71 to -65.55) | 0.18 | -45.62 (-48.08 to -43.20) |
| baseline against itself | 68.66 | +0.00 (+0.00 to +0.00) | 45.80 | +0.00 (+0.00 to +0.00) |

**Guard: slice H, graded (143 queries for nDCG@10, 79 for recall@10)**

| Arm | nDCG@10 | difference (95 % interval) | recall@10 | difference (95 % interval) |
|---|---:|---:|---:|---:|
| eg2-768 | 31.48 | +0.00 (+0.00 to +0.00) | 38.96 | +0.00 (+0.00 to +0.00) |
| eg2-512 | 29.44 | -2.05 (-3.61 to -0.57) | 37.48 | -1.48 (-6.75 to +3.38) |
| eg2-256 | 28.45 | -3.03 (-6.25 to +0.12) | 38.26 | -0.70 (-8.02 to +6.22) |
| eg2-128 | 30.24 | -1.24 (-5.67 to +3.28) | 37.75 | -1.21 (-9.02 to +6.72) |
| eg2-256>768 | 31.48 | +0.00 (+0.00 to +0.00) | 38.96 | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | 31.48 | +0.00 (+0.00 to +0.00) | 38.96 | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | 28.45 | -3.03 (-6.25 to +0.12) | 38.26 | -0.70 (-8.02 to +6.22) |
| student-768 | 48.09 | +16.61 (+12.37 to +20.96) | 69.16 | +30.20 (+19.92 to +40.59) |
| student-512 | 46.39 | +14.91 (+10.36 to +19.55) | 69.18 | +30.23 (+19.48 to +40.87) |
| student-256 | 46.19 | +14.71 (+9.83 to +19.81) | 67.09 | +28.13 (+17.24 to +38.85) |
| student-128 | 50.16 | +18.68 (+13.05 to +24.41) | 70.53 | +31.57 (+19.50 to +43.50) |
| reference-full | 49.62 | +18.14 (+12.45 to +23.93) | 67.87 | +28.91 (+15.94 to +41.77) |
| random | 2.08 | -29.40 (-34.44 to -24.54) | 1.94 | -37.02 (-46.49 to -27.87) |
| baseline against itself | 31.48 | +0.00 (+0.00 to +0.00) | 38.96 | +0.00 (+0.00 to +0.00) |

On H the lists of the two-stage arms are those of their second stage for all 170 queries: 152 queries have at most
1,000 candidate chunks, so the first stage selects all of them, and for the other 18 (up to 2,688 chunks) it lost
none of the top 10. The guard therefore says almost nothing about an index over a prefix.

**The rule, arm by arm**

| Arm (cheapest first) | Primary (R+T nDCG@10) | Confirming (S recall@10) | Guard (H nDCG@10) |
|---|---|---|---|
| eg2-128 | fails | fails | holds |
| eg2-256 | fails | fails | holds |
| eg2-512 | fails | fails | fails |
| eg2-128>256 | fails | fails | holds |
| eg2-128>768 | holds | fails | holds |
| eg2-256>768 | holds | holds | holds |

## 4. By slice and by the mode of the call

nDCG@10, difference to eg2-768 with its interval; the number of queries is in the heading. "Call semantic or hybrid"
counts a Haystack call without a mode as hybrid (ruling 2); "mode named" counts only calls that named one.

| Arm | R (46) | T (170) | R+T, call semantic or hybrid (155) | R+T, mode named semantic or hybrid (27) |
|---|---:|---:|---:|---:|
| eg2-768, value | 28.07 | 50.53 | 50.53 | 51.78 |
| eg2-512 | +0.32 (-1.63 to +2.20) | -1.06 (-2.57 to +0.38) | -1.26 (-2.84 to +0.26) | -2.89 (-7.52 to +0.49) |
| eg2-256 | +2.07 (-1.86 to +5.94) | -4.47 (-6.63 to -2.34) | -4.46 (-6.80 to -2.10) | -2.89 (-9.30 to +2.98) |
| eg2-128 | -6.68 (-12.39 to -1.11) | -13.26 (-16.28 to -10.22) | -13.43 (-16.52 to -10.34) | -16.46 (-23.58 to -9.82) |
| eg2-256>768 | +0.00 (+0.00 to +0.00) | -0.02 (-0.13 to +0.08) | -0.02 (-0.15 to +0.09) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -0.33 (-1.90 to +1.05) | -0.92 (-1.99 to +0.09) | -1.13 (-2.26 to -0.02) | -0.35 (-2.22 to +1.77) |
| eg2-128>256 | +1.95 (-1.96 to +5.82) | -4.25 (-6.34 to -2.20) | -4.26 (-6.50 to -2.05) | -2.52 (-8.86 to +3.23) |
| student-768 | +7.42 (+1.79 to +13.24) | +2.22 (-0.64 to +5.11) | +1.75 (-1.08 to +4.68) | +2.65 (-5.43 to +10.61) |
| student-512 | +7.05 (+1.02 to +13.31) | +1.87 (-1.20 to +5.01) | +1.37 (-1.73 to +4.54) | +1.50 (-8.64 to +11.69) |
| student-256 | +7.68 (+1.65 to +13.64) | +0.78 (-2.38 to +3.99) | +0.07 (-3.09 to +3.41) | +0.42 (-8.03 to +9.31) |
| student-128 | +8.16 (+1.62 to +14.88) | -2.58 (-5.78 to +0.64) | -2.81 (-6.05 to +0.52) | -1.67 (-11.22 to +7.90) |
| reference-full | +23.00 (+13.34 to +32.58) | +12.33 (+8.63 to +16.07) | +10.76 (+7.08 to +14.44) | +8.93 (-1.45 to +19.24) |
| random | -23.30 (-31.58 to -15.21) | -44.58 (-48.54 to -40.69) | -44.72 (-48.75 to -40.69) | -46.90 (-56.48 to -36.98) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

recall@10, the same:

| Arm | R (44) | T (169) | R+T, call semantic or hybrid (154) | R+T, mode named semantic or hybrid (27) |
|---|---:|---:|---:|---:|
| eg2-768, value | 29.71 | 48.60 | 48.86 | 54.00 |
| eg2-512 | -1.21 (-5.17 to +2.38) | -1.52 (-3.44 to +0.31) | -1.90 (-3.95 to +0.07) | -5.28 (-10.60 to -0.90) |
| eg2-256 | +0.48 (-6.23 to +6.20) | -4.38 (-7.17 to -1.58) | -4.82 (-7.74 to -1.83) | -5.72 (-13.88 to +1.85) |
| eg2-128 | -8.80 (-17.33 to -1.06) | -14.26 (-17.79 to -10.79) | -14.57 (-18.29 to -10.89) | -22.27 (-32.53 to -12.72) |
| eg2-256>768 | +0.00 (+0.00 to +0.00) | -0.07 (-0.31 to +0.12) | -0.08 (-0.34 to +0.13) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -2.19 (-7.82 to +1.76) | -0.76 (-2.49 to +1.20) | -1.24 (-3.10 to +0.89) | +0.68 (-5.56 to +9.63) |
| eg2-128>256 | +0.23 (-6.44 to +5.92) | -4.34 (-7.08 to -1.71) | -4.85 (-7.66 to -2.02) | -4.98 (-12.97 to +2.41) |
| student-768 | +6.99 (-1.91 to +15.31) | +1.49 (-2.09 to +5.15) | +1.15 (-2.39 to +4.75) | +2.52 (-8.28 to +14.10) |
| student-512 | +6.27 (-3.14 to +15.45) | +1.11 (-2.54 to +4.88) | +0.69 (-2.95 to +4.37) | +0.05 (-12.48 to +12.83) |
| student-256 | +6.16 (-3.60 to +15.49) | +1.02 (-3.21 to +5.41) | +0.34 (-3.90 to +4.75) | -1.06 (-12.54 to +11.19) |
| student-128 | +7.25 (-2.75 to +16.75) | -2.57 (-6.32 to +1.30) | -3.17 (-7.23 to +0.87) | -3.87 (-18.06 to +10.18) |
| reference-full | +20.80 (+7.55 to +33.37) | +13.67 (+9.19 to +18.18) | +12.75 (+8.03 to +17.49) | +9.67 (-4.16 to +22.41) |
| random | -22.09 (-33.85 to -9.79) | -44.02 (-48.48 to -39.63) | -44.54 (-49.21 to -39.96) | -50.30 (-61.46 to -38.70) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

R alone (46 queries) cannot tell 512 or 256 from 768: its intervals are 4 to 8 points wide for nDCG@10 and 8 to 12
for recall@10. The loss at 256 is carried by T (−4.47 nDCG@10, −4.38 recall@10) and by the synthetic slice. 27
queries named a semantic or hybrid mode; their intervals are up to 28 points wide.

A two-stage arm against the arm of its second stage (the other two-stage arms have eg2-768 as second stage and are
in the tables above); difference, interval and number of queries:

| Comparison | R+T nDCG@10 | R+T recall@10 | S recall@10 of the target | S MRR@10 |
|---|---:|---:|---:|---:|
| eg2-128>256 against eg2-256 | +0.15 (-0.31 to +0.66), 216 | -0.02 (-0.81 to +0.78), 213 | -1.23 (-2.05 to -0.49), 1219 | -0.26 (-0.57 to -0.01), 1219 |


## 5. Controls

- **The harness tells arms apart.** The random ranking scores 5.70 nDCG@10 on R+T against 45.75, 0.49 recall@10 on S
  against 68.66, 2.08 on H against 31.48. No ranking scores above 1 on any query.
- **The harness invents no difference.** eg2-768 against itself through the same code: difference and interval
  exactly 0 in every table.
- **Independent recomputation [R].** `recheck_ranking.py` recomputed, with numpy on the CPU and its own code, the
  lists of three arms (768, 128, 128>768) for 8 seeded queries of each slice: 96 of 96 lists hold the same units in
  the same order as `rank.py` wrote.
- **The query's own conversation.** Of the top pieces of eg2-768, those that hold the query's text character for
  character are 6 in slice R (all in the list of one query of 46) and 2 in slice T (2 queries of 170); with case
  and white space folded they are 6 in R (the same query) and 12 in T (3 queries). The time and family rule does not
  let the asking conversation through in bulk; a few queries find passages that hold their words.
- **Queries without a value counted as 0** (the alternative of **[D]**): the verdicts of the rule do not change.

| Arm | R+T nDCG@10 (216) | R+T recall@10 (216) | H nDCG@10 (170) |
|---|---:|---:|---:|
| eg2-768, value | 45.75 | 44.08 | 26.48 |
| eg2-512 | -0.76 (-2.03 to +0.44) | -1.44 (-3.12 to +0.19) | -1.72 (-3.06 to -0.46) |
| eg2-256 | -3.07 (-5.04 to -1.18) | -3.33 (-5.93 to -0.83) | -2.55 (-5.22 to +0.13) |
| eg2-128 | -11.86 (-14.51 to -9.24) | -12.95 (-16.24 to -9.88) | -1.04 (-4.83 to +2.58) |
| eg2-256>768 | -0.01 (-0.11 to +0.06) | -0.06 (-0.24 to +0.09) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -0.80 (-1.70 to +0.07) | -1.04 (-2.78 to +0.71) | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | -2.92 (-4.81 to -1.06) | -3.35 (-5.90 to -0.94) | -2.55 (-5.22 to +0.13) |
| student-768 | +3.33 (+0.80 to +5.92) | +2.59 (-0.70 to +5.95) | +13.97 (+10.33 to +17.73) |
| student-512 | +2.98 (+0.25 to +5.78) | +2.15 (-1.29 to +5.62) | +12.54 (+8.68 to +16.56) |
| student-256 | +2.25 (-0.55 to +5.14) | +2.06 (-1.79 to +5.91) | +12.37 (+8.12 to +16.83) |
| student-128 | -0.29 (-3.23 to +2.69) | -0.53 (-4.21 to +3.07) | +15.71 (+10.81 to +20.57) |
| reference-full | +14.60 (+10.96 to +18.18) | +14.93 (+10.54 to +19.34) | +15.26 (+10.24 to +20.21) |
| random | -40.05 (-43.80 to -36.30) | -38.94 (-43.40 to -34.41) | -24.73 (-29.31 to -20.25) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

- **Share of the eg2-768 top 10 that an arm keeps** (the label-free figure of the method):

| Arm | R | T | S | H |
|---|---:|---:|---:|---:|
| eg2-512 | 0.876 | 0.762 | 0.825 | 0.882 |
| eg2-256 | 0.696 | 0.546 | 0.647 | 0.768 |
| eg2-128 | 0.485 | 0.304 | 0.384 | 0.582 |
| eg2-256>768 | 1.000 | 0.996 | 0.999 | 1.000 |
| eg2-128>768 | 0.937 | 0.852 | 0.896 | 1.000 |
| eg2-128>256 | 0.689 | 0.546 | 0.637 | 0.768 |
| student-768 | 0.500 | 0.410 | 0.514 | 0.641 |
| student-512 | 0.474 | 0.406 | 0.508 | 0.630 |
| student-256 | 0.433 | 0.366 | 0.468 | 0.591 |
| student-128 | 0.328 | 0.281 | 0.387 | 0.501 |
| reference-full | 0.293 | 0.251 | 0.374 | 0.524 |
| random | 0.009 | 0.002 | 0.002 | 0.157 |

## 6. What the figures do and do not show

- The widths lose in the order the public benchmarks suggest, and more: on our real queries 256 dimensions cost 3.1
  points of nDCG@10 and 128 cost 11.9 (the public code benchmark: 2.5 and 7.3).
- The two measures that the rule compares agree in direction for every arm of the stock model; they disagree in
  verdict only for eg2-128>768, where the synthetic queries (written from one passage, target one session) punish
  the loss of exact neighbours more than the graded real queries do.
- **Slice H is weak evidence.** 27 of its 170 queries have nothing above grade 0 in their pool and 91 nothing of
  grade 2 or 3; 87 % of its pooled pairs are graded 0. Half of the best chunks of eg2-768 are single tags (847 of
  1,700), and the judge sees the chunk, not the record. A query has 53 to 383 candidate records. The non-monotonic
  order of the widths on H (128 above 512) is within its intervals.
- **The judge rarely answers 2**: of 20,408 grades 55 % are 0, 23 % are 1, 4 % are 2 and 18 % are 3. No person has
  checked a sample of the grades.
- T's queries were asked of Haystack and are run on Chronicle's corpus; Haystack's queries are longer (median 111
  bytes over the dataset) than Chronicle's own (25 bytes). T is not a confirmation of R. On nDCG@10 T's difference
  lies inside R's interval for eg2-512 (R +0.32, T −1.06: the signs differ), and with the same sign for
  eg2-128>768, student-768 and student-512. They differ for eg2-256 and eg2-128>256 (R about +2, T about −4.4), for student-256 and student-128 (R +7.7 and
  +8.2; T +0.8 and −2.6), and in size for eg2-128 (R −6.7, T −13.3) and the reference (R +23.0, T +12.3): for these
  T's difference lies outside R's interval.
- The corpus is a sample of 3,953 of about 12,400 sessions. What the differences between arms are on the full
  archive, this run does not show.
- The student and the reference keep 41 to 51 % and 25 to 37 % of the stock model's top 10 on Chronicle's slices.
  Their better scores come mostly from other sessions, which the pool grades because every arm's top 10 is in it:
  of student-768's +3.33 points of nDCG@10 on R+T, +0.81 come from sessions that eg2-768 also has in its top 10
  (ranked or graded better) and +2.52 net from the sessions the two lists do not share (what the student's own
  sessions add less what the sessions only eg2-768 has had); of the reference's +14.60, +1.01 and +13.59 net.

## 7. Definitions made and places where the method was open

1. **nDCG and recall over the pool [D].** A session's grade under an arm is the grade of that arm's best piece of
   it (the brief). The ideal ranking of a query is its whole pool, each session at the highest grade any of its
   graded pieces got, whoever retrieved it. recall@10 counts sessions graded 2 or 3 and divides by the smaller of
   10 and the number of such sessions in the pool. Queries without a value are left out; the alternative is in
   section 5.
   **Changed after the review.** The first version left the random control's pieces out of the ideal ranking while
   counting them in the control's own score: the control scored 1.18 on one query, and two queries where only the
   control had found a relevant session had no recall. The coordinator ruled one ideal for every ranking, the
   control included, and everything was measured again (`results/metrics-before-review.json` keeps the first
   version). No verdict of the rule changed. Primary differences (R+T nDCG@10), before and after: eg2-512 −0.77 and
   −0.76; eg2-256 −3.06 and −3.07; eg2-128 −11.90 and −11.86; eg2-256>768 −0.01 and −0.01; eg2-128>768 −0.79 and
   −0.80; eg2-128>256 −2.91 and −2.92; student-768 +3.32 and +3.33; student-512 +2.98 and +2.98; student-256 +2.25
   and +2.25; student-128 −0.27 and −0.29; reference +14.99 and +14.60. The value of eg2-768 went from 45.86 to
   45.75, the control's from 6.50 to 5.70; recall@10 has 213 queries instead of 211. The confirming table has no
   labels and did not change (eg2-512 −1.72, eg2-256 −4.02, eg2-128 −18.70, student-768 +2.38, student-128 −8.20,
   reference +4.59). The guard: eg2-512 −1.99 and −2.05, its interval below zero in both.
   The gate on ungraded pairs was also corrected to divide by pairs (18,903) and not by the places they hold in
   top lists (50,180); no pair of this run is ungraded.
2. **"Where the primary and the confirming measure disagree, the rule yields nothing" [D]** is applied per arm;
   section 1 gives the other reading.
3. **The second attempt of the query writer [D]** samples (temperature 0.7, top-p 0.9, seed 20261205); the first is
   greedy. A greedy second attempt would repeat the first.
4. **The judge's prompt** asks for a reason of at most 25 words and then `GRADE: d`; temperature 0, at most 96
   tokens. Prompt id `1e4258799821a5e1`; writer's prompt id `1bd3b3a4d8ba02e9` (the first 16 hexadecimal digits of
   the SHA-256 of the prompt text in `benchmark_eval.py`). The weights are a local copy of
   `Qwen/Qwen3-30B-A3B-Instruct-2507` found on this host; a local copy carries no revision of the hub, so the record
   holds the SHA-256 of its `config.json` (`a1ee086a…`) and of its weight index (`8dde190b…`). vLLM 0.32.0, in
   process, one GPU.
5. **Texts go through the tokenizer, not the model's multimodal processor.** The processor of EmbeddingGemma 2
   refuses a text that holds an image placeholder without an image, and transcripts hold such strings; a text-only
   server embeds the token. Pooling and normalisation are the model's own configuration, computed in 4-byte floats;
   the path agrees with sentence-transformers' `encode` to a cosine of 0.99999 on plain sentences for all three
   models. Weights in bfloat16, as production. Nothing was cut: the longest text has 2,057 tokens.
6. **The student's configuration limits a text to 1,024 tokens**; the benchmark did not apply the limit (the same
   treatment as the stock model). How many pieces exceed 1,024 tokens was not counted.
7. **The reference model's instruction**: "Given a search query, retrieve passages of engineering work sessions
   (conversations, code and tool output) that are relevant to the query", before the query only.
8. **Vectors are stored as 2-byte floats** at full width and cut at ranking time; ranking computes in 4-byte floats.
   Equal scores (restored copies of a session have equal pieces) are ordered by the session's place in the sample.
9. **The first report and the second pass.** The measures were first computed without the reference model
   (`results/metrics-without-reference.json`, under the first definition of the ideal); its top 10 then joined the
   pool (2,285 more pairs, 2,277 of them newly graded) and everything was measured again. The verdicts of the rule
   are the same in both; values fell by about 3 points for every arm because the pool's ideal ranking improved
   (eg2-768 on R+T: 48.67, then 45.86).
10. **The smoke run** used 50 of T's queries and every tenth session (396 sessions, 228,763 pieces), the widths of
    the stock model and the random control. Its checks held: every stage wrote output for all 50 queries, 1,661 of
    1,661 pairs were graded, the self-comparison was exactly 0. Its 1,661 grades are in the one store of grades and
    were not asked again.

11. **The time rule's bounds are rounded to milliseconds** (a session's start and last timestamp, a call's time, a
    filter's bound); the service compares at its own precision. No session of this run starts within the same
    millisecond as a bound.
12. **The store of grades belongs to one export.** A grade is found again by the key of its piece; the key of a
    Haystack chunk (record, pointer, part) holds nothing of the chunk's content. The store is therefore bound to
    the exports it was made on (`judge/exports.json`: a digest of every sampled session's published view and piece
    count, and of every listed record's key and revision); `judge.py` and `measure.py` refuse a run made of other
    exports. The existing store was bound by hand to this run's exports, the only ones there are.

## 8. Times and GPU hours

| Stage | Wall time | GPU time |
|---|---:|---:|
| Smoke: embed 228,763 pieces on 6 GPUs; rank; judge 1,661 pairs; measure | 5 min; 34 s; 11 min (10 of them loading); 4 s | 0.6 h |
| Embed the corpus with the stock model, 6 GPUs | 19 min | 1.7 h |
| Embed the corpus with the student, 6 GPUs | 19 min | 1.8 h |
| Embed the corpus with the reference model, 6 GPUs | 87 min | 8.5 h |
| Queries and Haystack's chunks, three models | about 1 min a table | 0.3 h |
| Write 1,500 synthetic queries | 3.6 min (35 s of writing) | 0.06 h |
| Rank (all arms, four slices) | 3 min | 0.05 h |
| Judge: 16,470 pairs, then 2,277 | 6 min and 3.7 min (161 s and 29 s of grading) | 0.16 h |
| Measure (bootstrap, CPU) | 3.5 min | – |

About 13 GPU hours on GPUs 1 to 7; GPU 0 was not used. The projection made after the smoke run (stock model 23
minutes on 6 GPUs, the reference about 2.5 hours) was met or undercut. The vectors that later units read:
`runs/tuning/vectors/<model>/chronicle/texts.f16.npy` (2.9 GB each for the stock model and the student, 15.2 GB for
the reference), rows in the order of `runs/tuning/chronicle/texts.jsonl`.

## 9. Not done

- The held-out split: not used in any stage; to be scored once by the coordinator's decision.
- No person spot-checked the grades.
- The grades cannot be carried to a later export of the corpora (an edited Haystack record would otherwise keep
  the grade of its old text): a new export needs a new store and new grades. Keys with a digest of the content
  would lift the limit; they were not introduced, by the coordinator's ruling.
- Storage and query latency of PostgreSQL with pgvector at each width (the design's second measure) is not part of
  this unit.
- An approximate index was not built: the two-stage arms model an index that returns the exact 1,000 nearest pieces
  by the prefix. A real HNSW index returns an approximation of them.
- The two-stage arms were not measured on a Haystack corpus large enough for the first stage to matter (section 3).

## 10. Reproducing

    python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'      # 70 tests

`prepare_run.py` (tables and candidates), `embed.py` (one table, one model; shards over GPUs, then `--merge`),
`write_queries.py` (slice S), `rank.py`, `pool.py`, `judge.py`, `measure.py`, `results_tables.py` (the tables above
from `results/metrics.json`), `recheck_ranking.py`. The Python for the GPU stages needs torch, numpy,
sentence-transformers and, for the judge and the writer, vLLM; on this host it is the environment of the
neighbouring embedding project, entered without sudo.
