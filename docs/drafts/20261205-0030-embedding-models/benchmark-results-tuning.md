# The benchmark of the services' own search: results on the tuning split

Unit B1 of the campaign "embedding models", part B. Run on 2026-12-05 (UTC). Aggregates only: no query, no piece,
no record, no id. The per-query figures, the pools, the grades, the vectors and the logs are private, in the
benchmark's data directory under `runs/tuning/` and `judge/`. The dataset is described in
[benchmark-dataset.md](benchmark-dataset.md); the scripts are in `scripts/embedding-benchmark/`.

The held-out queries were not embedded, ranked, graded or read: `prepare_run.py` takes the queries whose split is
"tuning" and nothing else reaches a run.

All figures are points of a 0 to 100 scale. A difference is to **eg2-768** (EmbeddingGemma 2, stock, 768 dimensions:
what production serves) over the same queries, with the 95 % interval of a paired bootstrap over queries (10,000
resamples, seed 20261205). Marks: **[R]** run for this document; **[D]** a definition this unit made where the
method left the case open (section 7).

## 1. What the rule yields

- **Among the widths: nothing.** No shorter vector of the stock model meets the rule. 512 dimensions lose 0.77
  points of graded nDCG@10 on the real queries (interval −2.03 to +0.44: the lower end is 0.03 beyond the bound of
  −2.0), lose 1.72 points of recall@10 on the synthetic slice (the bound is −1.0), and fail the guard on Haystack.
  256 dimensions lose 3.06 and 4.02 points, 128 dimensions 11.90 and 18.70.
- **Among the two-stage arms: eg2-256>768**, the index over the 256-dimension prefix with the final ranking by the
  stored 768-dimension vector. It differs from 768 by −0.01 points on the real queries (interval −0.11 to +0.06) and
  by −0.08 on the synthetic slice, and keeps 99.6 to 100 % of the 768 top 10.
- **eg2-128>768** (index over the 128 prefix) holds on the real queries (−0.79, interval −1.70 to +0.08) and fails on
  the synthetic slice (−1.97, interval −3.04 to −0.98): the primary and the confirming measure disagree for it. The
  rule says that it then yields nothing; read per arm **[D]**, the cheapest arm for which all three hold is still
  eg2-256>768. Read as "any disagreement voids the family", the two-stage family yields nothing. Both figures are in
  section 3.
- **eg2-128>256** (stored 256, index over 128) fails as 256 itself does (−2.91, −5.25): what it loses, it loses by
  storing 256, not by the index.

Not part of the rule, and stated because the instruction on the October student was "comparison only": the student
is level with or above the stock model at every width on the real queries (768: +3.32, interval +0.78 to +5.90;
128: −0.27, interval −3.22 to +2.73) and loses 8.20 points at 128 on the synthetic slice. The reference model
(Qwen3-Embedding-8B, 4,096 dimensions) is 14.99 points above the stock model on the real queries.

## 2. What was run

| Slice | Queries | Corpus | Candidates of a query | Measure |
|---|---|---|---|---|
| R | Chronicle's real queries, tuning | 3,953 sessions, 1,858,117 pieces | time and family rule, the call's filters | graded |
| T | Haystack's real queries, tuning | the same | time and family rule | graded |
| S | synthetic queries | the same | every session | target in the top 10 |
| H | Haystack's real queries, tuning | 602 records, 4,300 chunks | created before the call, the call's filters | graded |

| Slice | Queries of the slice | Left out: fewer than 20 candidates | Left out: an ungraded pair | Scored | Without nDCG | Without recall | Ranked pairs | Ungraded |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| R | 54 | 8 | 0 | 46 | 0 | 4 | 5980 | 0 |
| T | 170 | 0 | 0 | 170 | 0 | 1 | 22100 | 0 |
| H | 170 | 0 | 0 | 170 | 27 | 91 | 22100 | 0 |

- R: 8 of the 54 queries have fewer than 20 candidate sessions once the call's project and time filters hold and
  are left out (they stay in the dataset). T and H lose none.
- S: 1,500 pieces were drawn (seed 20261205) from the 1,559,801 pieces of at least 400 bytes; 1,219 queries were
  kept. The first attempt copied more than three consecutive words of its passage for 353 pieces; the second attempt
  for 281 of those, which were dropped. No answer was empty. 69 of the kept queries have fewer than 6 or more than 14
  words (the prompt asks for 6 to 14; the method drops for copying and emptiness only): median 8 words.
- A query "without nDCG" has nothing above grade 0 in its pool, one "without recall" nothing of grade 2 or 3; they
  are left out of that measure for every arm **[D]** (section 5 gives the same figures with them counted as 0).
- No pair was left ungraded: the judge's answer parsed for 20,408 of 20,408 pairs.

Arms **[R]**: `eg2-N`, the stock model cut to its leading N components and normalised; `eg2-A>B`, the 1,000 nearest
candidate pieces by the A prefix ranked again by the B prefix; `student-N`, the October student, the same cut;
`reference-full`, Qwen3-Embedding-8B at 4,096 dimensions with an instruction before the query; `random`, ten
candidates in a seeded random order. Search is exact cosine over every candidate piece; a session's (record's) score
is its best piece's; production's prompts for the stock model and the student.

## 3. Results

**Primary: slices R and T together, graded (216 queries for nDCG@10, 211 for recall@10)**

| Arm | nDCG@10 | difference (95 % interval) | recall@10 | difference (95 % interval) |
|---|---:|---:|---:|---:|
| eg2-768 | 45.86 | +0.00 (+0.00 to +0.00) | 45.20 | +0.00 (+0.00 to +0.00) |
| eg2-512 | 45.09 | -0.77 (-2.03 to +0.44) | 43.71 | -1.49 (-3.21 to +0.17) |
| eg2-256 | 42.80 | -3.06 (-5.03 to -1.16) | 41.83 | -3.37 (-6.02 to -0.78) |
| eg2-128 | 33.97 | -11.90 (-14.55 to -9.25) | 31.95 | -13.25 (-16.62 to -9.98) |
| eg2-256>768 | 45.85 | -0.01 (-0.11 to +0.06) | 45.14 | -0.06 (-0.25 to +0.09) |
| eg2-128>768 | 45.07 | -0.79 (-1.70 to +0.08) | 44.15 | -1.05 (-2.84 to +0.80) |
| eg2-128>256 | 42.95 | -2.91 (-4.81 to -1.04) | 41.81 | -3.39 (-5.99 to -0.90) |
| student-768 | 49.18 | +3.32 (+0.78 to +5.90) | 47.81 | +2.61 (-0.80 to +6.00) |
| student-512 | 48.84 | +2.98 (+0.25 to +5.79) | 47.34 | +2.14 (-1.39 to +5.78) |
| student-256 | 48.12 | +2.25 (-0.54 to +5.14) | 47.30 | +2.10 (-1.83 to +6.12) |
| student-128 | 45.60 | -0.27 (-3.22 to +2.73) | 44.90 | -0.30 (-4.01 to +3.51) |
| reference-full | 60.85 | +14.99 (+11.31 to +18.62) | 60.61 | +15.41 (+10.94 to +20.03) |
| random | 6.50 | -39.37 (-43.37 to -35.20) | 4.63 | -40.57 (-44.79 to -36.29) |
| baseline against itself | 45.86 | +0.00 (+0.00 to +0.00) | 45.20 | +0.00 (+0.00 to +0.00) |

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
| eg2-768 | 31.66 | +0.00 (+0.00 to +0.00) | 39.02 | +0.00 (+0.00 to +0.00) |
| eg2-512 | 29.67 | -1.99 (-3.57 to -0.51) | 37.55 | -1.48 (-6.75 to +3.38) |
| eg2-256 | 28.62 | -3.05 (-6.29 to +0.10) | 38.32 | -0.70 (-8.02 to +6.22) |
| eg2-128 | 30.50 | -1.16 (-5.66 to +3.38) | 37.81 | -1.21 (-9.02 to +6.72) |
| eg2-256>768 | 31.66 | +0.00 (+0.00 to +0.00) | 39.02 | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | 31.66 | +0.00 (+0.00 to +0.00) | 39.02 | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | 28.62 | -3.05 (-6.29 to +0.10) | 38.32 | -0.70 (-8.02 to +6.22) |
| student-768 | 48.59 | +16.93 (+12.66 to +21.33) | 69.35 | +30.33 (+20.01 to +40.72) |
| student-512 | 46.84 | +15.17 (+10.62 to +19.82) | 69.37 | +30.35 (+19.62 to +40.97) |
| student-256 | 46.66 | +15.00 (+10.09 to +20.14) | 67.28 | +28.26 (+17.38 to +38.99) |
| student-128 | 50.68 | +19.01 (+13.34 to +24.77) | 70.78 | +31.76 (+19.65 to +43.71) |
| reference-full | 50.10 | +18.44 (+12.69 to +24.28) | 68.06 | +29.04 (+16.01 to +41.86) |
| random | 2.22 | -29.45 (-34.50 to -24.57) | 2.00 | -37.02 (-46.49 to -27.87) |
| baseline against itself | 31.66 | +0.00 (+0.00 to +0.00) | 39.02 | +0.00 (+0.00 to +0.00) |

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
| eg2-768, value | 28.42 | 50.58 | 50.56 | 51.78 |
| eg2-512 | +0.28 (-1.68 to +2.18) | -1.05 (-2.57 to +0.39) | -1.25 (-2.83 to +0.27) | -2.89 (-7.52 to +0.49) |
| eg2-256 | +2.02 (-1.92 to +5.90) | -4.44 (-6.60 to -2.30) | -4.43 (-6.77 to -2.06) | -2.89 (-9.30 to +2.98) |
| eg2-128 | -6.87 (-12.62 to -1.24) | -13.25 (-16.28 to -10.22) | -13.42 (-16.51 to -10.32) | -16.46 (-23.58 to -9.82) |
| eg2-256>768 | +0.00 (+0.00 to +0.00) | -0.02 (-0.13 to +0.08) | -0.02 (-0.15 to +0.09) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -0.33 (-1.89 to +1.05) | -0.91 (-1.97 to +0.10) | -1.13 (-2.26 to -0.01) | -0.35 (-2.22 to +1.77) |
| eg2-128>256 | +1.90 (-2.01 to +5.76) | -4.22 (-6.31 to -2.16) | -4.24 (-6.47 to -2.01) | -2.52 (-8.86 to +3.23) |
| student-768 | +7.40 (+1.77 to +13.21) | +2.21 (-0.66 to +5.10) | +1.74 (-1.09 to +4.67) | +2.65 (-5.43 to +10.61) |
| student-512 | +7.13 (+1.07 to +13.38) | +1.86 (-1.21 to +5.00) | +1.36 (-1.74 to +4.54) | +1.50 (-8.64 to +11.69) |
| student-256 | +7.75 (+1.71 to +13.73) | +0.77 (-2.39 to +3.98) | +0.07 (-3.10 to +3.42) | +0.42 (-8.03 to +9.31) |
| student-128 | +8.33 (+1.70 to +15.11) | -2.59 (-5.80 to +0.63) | -2.81 (-6.05 to +0.52) | -1.67 (-11.22 to +7.90) |
| reference-full | +24.60 (+14.75 to +34.13) | +12.39 (+8.67 to +16.17) | +10.80 (+7.12 to +14.49) | +8.93 (-1.45 to +19.24) |
| random | -20.15 (-30.12 to -9.36) | -44.57 (-48.52 to -40.66) | -44.70 (-48.75 to -40.67) | -46.90 (-56.48 to -36.98) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

R alone (46 queries) cannot tell 512 or 256 from 768: its intervals are 4 to 8 points wide. The loss at 256 is
carried by T (−4.44) and by the synthetic slice. 27 queries named a semantic or hybrid mode; their intervals are up
to 20 points wide.

## 5. Controls

- **The harness tells arms apart.** The random ranking scores 6.50 nDCG@10 on R+T against 45.86, 0.49 recall@10 on S
  against 68.66, 2.22 on H against 31.66.
- **The harness invents no difference.** eg2-768 against itself through the same code: difference and interval
  exactly 0 in every table.
- **Independent recomputation [R].** `recheck_ranking.py` recomputed, with numpy on the CPU and its own code, the
  lists of three arms (768, 128, 128>768) for 8 seeded queries of each slice: 96 of 96 lists hold the same units in
  the same order as `rank.py` wrote.
- **The query's own conversation.** Of the top pieces of eg2-768, 6 hold the query's text literally in slice R (all
  in the list of one query of 46) and 12 in slice T (3 queries of 170). The time and family rule does not let the
  asking conversation through in bulk; 4 queries find passages that quote their words.
- **Queries without a value counted as 0** (the alternative of **[D]**): the verdicts of the rule do not change.

| Arm | R+T nDCG@10 (216) | R+T recall@10 (216) | H nDCG@10 (170) |
|---|---:|---:|---:|
| eg2-768, value | 45.86 | 44.15 | 26.64 |
| eg2-512 | -0.77 (-2.03 to +0.44) | -1.46 (-3.15 to +0.19) | -1.68 (-3.03 to -0.39) |
| eg2-256 | -3.06 (-5.03 to -1.16) | -3.29 (-5.90 to -0.78) | -2.56 (-5.24 to +0.13) |
| eg2-128 | -11.90 (-14.55 to -9.25) | -12.95 (-16.24 to -9.88) | -0.98 (-4.79 to +2.69) |
| eg2-256>768 | -0.01 (-0.11 to +0.06) | -0.06 (-0.24 to +0.09) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -0.79 (-1.70 to +0.08) | -1.02 (-2.77 to +0.72) | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | -2.91 (-4.81 to -1.04) | -3.31 (-5.86 to -0.89) | -2.56 (-5.24 to +0.13) |
| student-768 | +3.32 (+0.78 to +5.90) | +2.55 (-0.78 to +5.90) | +14.24 (+10.55 to +18.03) |
| student-512 | +2.98 (+0.25 to +5.79) | +2.09 (-1.35 to +5.57) | +12.76 (+8.89 to +16.82) |
| student-256 | +2.25 (-0.54 to +5.14) | +2.06 (-1.79 to +5.92) | +12.62 (+8.35 to +17.10) |
| student-128 | -0.27 (-3.22 to +2.73) | -0.30 (-4.08 to +3.41) | +15.99 (+11.08 to +20.92) |
| reference-full | +14.99 (+11.31 to +18.62) | +15.05 (+10.63 to +19.49) | +15.51 (+10.40 to +20.51) |
| random | -39.37 (-43.37 to -35.20) | -39.63 (-43.87 to -35.49) | -24.77 (-29.36 to -20.26) |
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
- **The judge rarely answers 2**: of 20,408 grades 55 % are 0, 23 % are 1, 4 % are 2 and 18 % are 3. recall@10
  (grades 2 and 3) is therefore close to "found a grade 3". No person has checked a sample of the grades.
- T's queries were asked of Haystack and are run on Chronicle's corpus; Haystack's queries are longer (median 111
  bytes over the dataset) than Chronicle's own (25 bytes). R and T do not disagree beyond R's intervals.
- The corpus is a sample of 3,953 of about 12,400 sessions. A full archive has about three times as many pieces
  competing for a place in the top 10; the differences between arms can be larger there, not smaller.
- The student and the reference keep 41 to 51 % and 25 to 37 % of the stock model's top 10 on Chronicle's slices:
  their better scores come from other sessions, which the pool grades because every arm's top 10 is in it.

## 7. Definitions made and places where the method was open

1. **nDCG and recall over the pool [D].** A session's grade under an arm is the grade of that arm's best piece of
   it (the brief). The ideal ranking of a query is its pool, each session at the highest grade any of its graded
   pieces got, the control's pieces not counted. recall@10 counts sessions graded 2 or 3 and divides by the smaller
   of 10 and the number of such sessions in the pool. Queries without a value are left out; the alternative is in
   section 5.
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
   (`results/metrics-without-reference.json`); its top 10 then joined the pool (2,277 more pairs) and everything was
   measured again. The verdicts of the rule are the same in both; values fell by about 3 points for every arm
   because the pool's ideal ranking improved (eg2-768 on R+T: 48.67, then 45.86).
10. **The smoke run** used 50 of T's queries and every tenth session (396 sessions, 228,763 pieces), the widths of
    the stock model and the random control. Its checks held: every stage wrote output for all 50 queries, 1,661 of
    1,661 pairs were graded, the self-comparison was exactly 0. Its 1,661 grades are in the one store of grades and
    were not asked again.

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

- The held-out split: untouched, to be scored once by the coordinator's decision.
- No person spot-checked the grades.
- Storage and query latency of PostgreSQL with pgvector at each width (the design's second measure) is not part of
  this unit.
- An approximate index was not built: the two-stage arms model an index that returns the exact 1,000 nearest pieces
  by the prefix. A real HNSW index returns an approximation of them.
- The two-stage arms were not measured on a Haystack corpus large enough for the first stage to matter (section 3).

## 10. Reproducing

    python3 -m unittest discover -s scripts/embedding-benchmark -p 'test_*.py'      # 63 tests

`prepare_run.py` (tables and candidates), `embed.py` (one table, one model; shards over GPUs, then `--merge`),
`write_queries.py` (slice S), `rank.py`, `pool.py`, `judge.py`, `measure.py`, `results_tables.py` (the tables above
from `results/metrics.json`), `recheck_ranking.py`. The Python for the GPU stages needs torch, numpy,
sentence-transformers and, for the judge and the writer, vLLM; on this host it is the environment of the
neighbouring embedding project, entered without sudo.
