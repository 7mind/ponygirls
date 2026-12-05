# A runtime upgrade and the embedding space: vLLM 0.32.0 to 0.34.0 on the benchmark of the services' own search

Unit R1 of the campaign "embedding models" (`../20261205-0030-embedding-models.md`), for the owner's answer Q450
(2026-12-05). Run on 2026-12-05 (UTC). Aggregates only: no query, no piece, no record, no id. The vectors, the
rankings, the pool and the per-query figures are private, in the benchmark's data directory under
`runs/r1-runtime/`; the servers' directories and logs are on the host that ran them (section 9).

## 1. The rule, written before any figure of a new arm was computed

Section 1 was written and sent to the coordinator at 17:35 UTC, while the first pass over the corpus was running
and before any ranking of a new arm existed.

The owner's answer names "the benchmark's rule of at most one point lost". The benchmark states it in these places,
quoted:

- The design, `docs/drafts/20261205-0030-embedding-models.md:397-399`: "**Rule, fixed before the first score.**
  Proposed: adopt the smallest dimension whose nDCG@10 on Chronicle's queries is at most 1.0 point below 768 (the
  interval's upper bound at most 2.0) and whose Haystack score does not fall by more than its noise; confirm once on
  the held-out part."
- The dataset, `benchmark-dataset.md:203-204`: "The rule reads a difference of 1.0 point of nDCG@10 with the
  interval's lower end at most 2.0 below."
- The harness, `scripts/embedding-benchmark/benchmark_eval.py:299-312`: `MAX_LOSS_POINTS = 1.0`,
  `MAX_LOSS_LOW_POINTS = 2.0`; `within_bounds`: "The primary and the confirming condition: the difference to the
  baseline is at least -1.0 point and the lower end of its interval at least -2.0 points (of the 0 to 100 scale).";
  `guard_holds`: "The guard: the interval of the difference does not lie entirely below zero."
- Which measure each condition reads, `scripts/embedding-benchmark/measure.py:216`:
  `primary, confirming, guard = result["slices"]["R+T"]["all"]["ndcg"], result["slices"]["S"]["recall"], result["slices"]["H"]["all"]["ndcg"]`;
  in the results, `benchmark-results-tuning.md:85`, `:104`, `:123` and `:148`: "Primary: slices R and T together,
  graded", "Confirming: slice S, without labels" (recall@10 of the target), "Guard: slice H, graded", and the
  heading "Primary (R+T nDCG@10) | Confirming (S recall@10) | Guard (H nDCG@10)".
- The interval, `benchmark-results-tuning.md:13-16`: "A difference is to **eg2-768** […] over the same queries, with
  the 95 % interval of a paired bootstrap over queries (10,000 resamples, seed 20261205)"
  (`benchmark_eval.py:279-280`, `paired_bootstrap`).
- Where the two disagree, `benchmark_eval.py:317-318` and `benchmark-results-tuning.md:306`: "Where the primary and
  the confirming condition disagree for an arm, that arm yields nothing".

The design's "upper bound at most 2.0" is the bound of the loss; the dataset and the harness state the same bound
as the lower end of the difference's interval, at least −2.0 points. The harness's form is the one applied.

**"The comparison holds" for `vllm034q` against `vllm032`**: with `vllm032` as the baseline over the same queries of
the tuning split, the harness's paired bootstrap (10,000 resamples, seed 20261205) gives (primary) a difference of
nDCG@10 on slices R and T together of at least −1.0 point with the lower end of its 95 % interval at least −2.0
points, (confirming) a difference of recall@10 of the target on slice S within the same two bounds, and (guard) an
interval of the difference of nDCG@10 on slice H that does not lie entirely below zero; all three, and a
disagreement of the primary and the confirming condition is "does not hold".

How the figure is computed, also fixed before it: `measure.py` compares every arm with `eg2-768`, and an arm with
another arm through its table `DIRECT` (the comparison it already makes of `eg2-128>256` with `eg2-256`: `compare`,
the same bootstrap and seed). The three server arms are added to that table with `vllm032` as the other arm; the
conditions are `benchmark_eval.within_bounds` and `benchmark_eval.guard_holds` applied to those comparisons. No
arithmetic is added. The control `vllm032-again` is read by the same three conditions and shows what the method
calls a difference where the runtime is the same.

## 2. The arms as run

**Runtimes.** vLLM 0.32.0 is `/nix/store/nrnibq4mdlaqd4bfaqyg231jx872ia3x-chronicle-embedding-runtime-0.32.0`,
the path the unit's brief names. vLLM 0.34.0 is
`/nix/store/81z4gsid9px6gz7vp13dg7rqsnlq9b12-chronicle-embedding-runtime-0.34.0`: the output path of
`callPackage nix/pkg/chronicle/embedding-runtime.nix { }` with the nixpkgs input of this branch's flake at
`1920f8e46` (`nix eval`, evaluation only; the path was in the store). The flake has no output of its own for the
runtime. `GET /version` of every started server answered its version.

**Each start**: `python3 model-runtime.py serve <configuration>`, the launcher and the middleware of `1920f8e46`
(copies whose SHA-256 are those of the tracked files), GPU 2 with no memory in use before it, `127.0.0.1:47412`, a
key made for the start and removed at its stop. The launcher's configuration: the weights' root and list of the
record (`google/embeddinggemma-2` at `914f7f89142e33e77833254d9c9b90c3cef7303b`, 13 files, the provisioned and
verified copy read in place), the runtime's `bin/chronicle-embedding-runtime`, `readyTimeout` 600, and the manifest
with `hfOverrides` `{"vision_config": null, "audio_config": null}`. The vLLM configuration: served name
`google/embeddinggemma-2`, `runner: pooling`, `dtype: bfloat16`, `max-model-len: 8192`,
`gpu-memory-utilization: 0.1`, `enforce-eager: true`. What vLLM logged as its arguments on all three starts, beside
those: `'middleware': ['embedding_manifest.Serving']` and
`'hf_overrides': {'audio_config': None, 'embedding_size': 768, 'matryoshka_dimensions': [768], 'vision_config': None}`.

**The manifest** is production's in every start, `today-768` of the record: 768 dimensions, not sent, revision
`914f7f89142e33e77833254d9c9b90c3cef7303b:vllm-0.32.0:bf16:text-only:8192:mean:768`, id `dd7f554c…f26be`, 646
bytes. The starts of 0.34.0 serve the same revision text: an upgrade without embedding again keeps the text that
names the space. `details.runtime`, which is no part of the identity, says `vllm 0.34.0` there. Every answer that
was taken carried that id as its one stamp.

**The requests** are those a service sends: `model`, `input` (the prompt before the text), `encoding_format: float`,
no `dimensions`. `scripts/embedding-benchmark/embed_server.py` sends a table's texts longest first (ties in the
table's order), so every start gets the same requests: the four query tables eight texts to a request, one request
at a time; the corpora 32 texts to a request, 48 requests open at once for Chronicle's pieces and 16 for Haystack's
chunks. That the requests of two starts are the same bytes follows from the script; it was not compared on the
wire.

| Start | Runtime | `GET /version` | `ready` | Embedded | Stopped |
|---|---|---|---|---|---|
| `032-a`, 17:29:14 | 0.32.0 | `0.32.0` | exit 0 after 134 s | the queries (R 54, T 170, H 170, S 1,219), Haystack's 4,300 chunks, Chronicle's 1,858,117 pieces | 18:36:21, GPU memory 0 |
| `032-b`, 18:36:21 | 0.32.0 | `0.32.0` | exit 0 after 112 s | the queries | 18:38:50, GPU memory 0 |
| `034-a`, 18:38:51 | 0.34.0 | `0.34.0` | exit 0 after 142 s | the queries | 18:41:46, GPU memory 0 |

A first attempt to start 0.32.0 at 17:26:51 ended after 26 seconds: vLLM refuses a configuration file whose name
does not end in `yaml` or `yml`. Nothing was embedded by it.

| Arm | Documents | Queries | Ranking file |
|---|---|---|---|
| `vllm032`, the baseline | `032-a` | `032-a` | `vllm032-full` |
| `vllm032-again`, the control | `032-a` | `032-b` | `vllm032-again-full` |
| `vllm034q`, the arm the owner's rule reads | `032-a` | `034-a` | `vllm034q-full` |
| `vllm034` | not run: the pass over the corpus took 63 minutes, over the 45 its condition allows | | |

**How the vectors enter a run.** The arms are in a run of their own, `runs/r1-runtime`: its corpus tables, query
tables and `prepare.json` are links to those of the run `tuning`, and its rankings are the 13 ranking files of
`tuning` (links) and the three above. Vectors are in the harness's layout (2-byte floats; the queries also as the
4-byte floats the servers returned), ranked by `rank.py --arms full` (exact cosine at 768 dimensions), pooled by
`pool.py`, graded by `judge.py` and measured by `measure.py --slices R,T,H,S`. The run `tuning` was not rewritten:
its `results/metrics.json` and `pool/record.json` have their times of the morning. The pool is that of `tuning`
and the pairs the three arms add, so the ideal ranking of a query can only have improved; section 4 gives the
stock arm's figures in both runs.

Only the tuning split was used. The query tables are the files of the run `tuning`, which by the benchmark's
documents hold no held-out query (R 54, T 170 and H 170 lines, the tuning counts; S is synthetic). The table of all
queries with their split was not opened by this unit.

## 3. The figure

Points of the 0 to 100 scale; a difference is to `vllm032` over the same queries, with the 95 % interval of
`measure.py`'s paired bootstrap (10,000 resamples, seed 20261205).

| Arm | Primary: R+T nDCG@10 (216 queries) | Confirming: S recall@10 of the target (1,219) | Guard: H nDCG@10 (143) | The rule |
|---|---|---|---|---|
| `vllm034q` | **+0.01 (−0.18 to +0.20)**: holds | +0.00 (−0.25 to +0.25): holds | −0.07 (−0.42 to +0.26): holds | **the comparison holds** |
| `vllm032-again` (the control) | +0.00 (+0.00 to +0.00): holds | +0.00 (+0.00 to +0.00): holds | +0.00 (+0.00 to +0.00): holds | holds |

The primary measure's bounds are −1.0 for the difference and −2.0 for the interval's lower end; `vllm034q` is at
+0.01 and −0.18. The control's differences are exactly zero: its top lists are those of the baseline for every
query (section 5), so the method calls nothing a difference where the runtime is the same.

On the measures the rule does not read:

| Arm | R+T recall@10 (213) | S MRR@10 (1,219) | H recall@10 (79) |
|---|---|---|---|
| `vllm034q` | −0.01 (−0.25 to +0.23) | −0.01 (−0.13 to +0.12) | +0.00 (+0.00 to +0.00) |
| `vllm032-again` | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

Counts of the run: R 46 scored queries of 54 (8 have fewer than 20 candidates, as in `tuning`), T 170, H 170; no
query was left out for an ungraded pair; 18,940 pairs (R 2,391, T 10,026, H 6,523), none ungraded.

## 4. The server's vectors and the benchmark's stock arm

Reported, no rule. `eg2-768` is the benchmark's stock arm, computed by the harness in its own process
(`embed.py`: the tokenizer and the transformer, pooling in 4-byte floats).

| Arm | R+T nDCG@10 | S recall@10 of the target | H nDCG@10 |
|---|---:|---:|---:|
| `eg2-768` in the run `tuning` | 45.75 | 68.66 | 31.48 |
| `eg2-768` in this run | 45.74 | 68.66 | 31.48 |
| `vllm032` | 45.54 | 68.50 | 31.19 |
| `vllm032-again` | 45.54 | 68.50 | 31.19 |
| `vllm034q` | 45.55 | 68.50 | 31.12 |
| `vllm032` against `eg2-768` | −0.20 (−0.52 to +0.11) | −0.16 (−0.41 to +0.00) | −0.29 (−0.82 to +0.19) |

The larger pool moved the stock arm's primary value by 0.01. The server's arm is below the stock arm on all three
measures, each interval reaching zero, and its top lists differ from the stock arm's more than those of the two
runtimes differ from each other (section 5). The stock arm stands for what a server computes to within about a
third of a point here; it is not the same ranking. What makes the difference (the harness's pooling in 4-byte
floats against the server's, the batches) was not looked for.

## 5. Top lists

For how many scored queries an arm's ten sessions (records, on H) are those of `vllm032`, as a set and in the same
order, and the mean share of `vllm032`'s ten that the arm keeps:

| Arm | R (46) | T (170) | S (1,219) | H (170) |
|---|---|---|---|---|
| `vllm032-again` | 46 and 46; 1.0000 | 170 and 170; 1.0000 | 1,219 and 1,219; 1.0000 | 170 and 170; 1.0000 |
| `vllm034q` | 43 and 36; 0.9935 | 151 and 104; 0.9882 | 1,127 and 885; 0.9923 | 158 and 137; 0.9924 |
| `eg2-768` | 39 and 20; 0.9783 | 126 and 53; 0.9712 | 939 and 430; 0.9747 | 149 and 105; 0.9871 |

Queries of 0.34.0 against documents of 0.32.0 give the same ten sessions as 0.32.0 alone for 89.8 % of the real
queries on Chronicle's corpus (194 of 216) and for 92.5 % of the synthetic ones, and keep 98.8 to 99.4 % of the
ten on average. The sessions that change are worth as much as those they replace: section 3.

## 6. The queries' vectors

The cosine of one query's two vectors, over the 1,613 rows of the four query tables (T and H hold the same 170
texts), from the 4-byte floats the servers returned, in double precision; the first percentile is numpy's.

| Compared | Smallest | First percentile | Median | Identical in every component |
|---|---:|---:|---:|---:|
| 0.32.0, two starts (`032-a`, `032-b`) | 1 − 7.8e-16 | 1 − 2.2e-16 | 1 | 1,366 of 1,613 |
| 0.32.0 against 0.34.0 (`032-a`, `034-a`) | 1 − 6.8e-5 (0.999932) | 1 − 5.0e-5 | 1 − 2.5e-5 | 355 of 1,613 |
| 0.32.0 against 0.34.0 (`032-b`, `034-a`) | 1 − 6.8e-5 | 1 − 5.0e-5 | 1 − 2.5e-5 | 351 of 1,613 |

The record's smallest cosine on its 303 public texts was 0.999913; these queries are shorter and differ a little
less. One thing here is not in the record, which found no identical vector between the runtimes among 606. Between
`032-a` and `034-a` the queries fall into two groups with nothing between them: 398 whose two vectors agree to
1 − cosine below 1e-12 (355 of them in every component; R 18, T 17, H 17, S 303), and 1,215 with 1 − cosine between
1e-6 and 1e-4. Of the 170 texts that T and H both hold, 15 are identical between the runtimes in both tables, 2 in
T only, 2 in H only and 151 in neither, so it is mostly the text that decides; a quarter of the texts under 80
characters are identical and a twentieth of the longer ones. No request held texts of one token count only, so a
batch without padding does not explain it. Why the two runtimes agree to the last bit for a quarter of these
queries was not found.

## 7. Refused texts and new grades

- **Refused: none.** 0 of the 1,858,117 pieces, 0 of the 4,300 chunks and 0 of the 1,613 queries of each start
  (bound for a stop: 0.1 % of the corpus). `embed_server.py` would have sent a refused request again one text at a
  time, kept a row of zeros for a text refused alone (cosine 0 with every query) and counted it by status, error
  type and whether the message names the context length. That is all the script does: it counts refusals and
  writes zeros. It does not itself stop a pass at the bound (the count was this unit's to read), and it does not
  align refusals across arms: the documents of every arm are the same vectors, so a refused document would have
  been the same row in every arm, but a query that one start refused and another answered would have been a row
  of zeros in one arm only. None occurred. The harness's stock arm had no refusal: `embed.py` calls the
  tokenizer without a limit, cuts nothing (its longest text has 2,057 tokens, against the server's limit of 8,192)
  and does not use the model's multimodal processor.
- **New graded pairs: 37** (R 3, T 23, H 11): the pairs of the three arms' top lists that the pool of `tuning` did
  not hold. The store held 20,408 grades and holds 20,445; the judge (the benchmark's
  `Qwen3-30B-A3B-Instruct-2507`, local, on GPU 2 after the servers were stopped) answered a grade for all 37. No
  figure was read before: `measure.py` ran after the judge, and counts no ungraded pair. No person checked the 37.

## 8. Times, the pass's rate and GPU hours

| Stage | Time (UTC) | Wall | GPU 2 |
|---|---|---:|---:|
| Start `032-a`: ready, the queries and Haystack's chunks (37 s), the corpus (3,781 s), stop | 17:29:14 to 18:36:21 | 67 min | 67 min |
| Start `032-b`: ready, the queries (35 s), stop | 18:36:21 to 18:38:50 | 2.5 min | 2.5 min |
| Start `034-a`: ready, the queries (31 s), stop | 18:38:51 to 18:41:46 | 2.9 min | 2.9 min |
| Rank: six runs of 12 to 19 s | 18:41:46 to 18:43:19 | 1.6 min | 1.6 min |
| Pool | 18:43:19 to 18:43:23 | 4 s | – |
| Judge: 141 s loading, 1.0 s grading | 18:43:23 to 18:45:55 | 2.5 min | 2.5 min |
| Measure (bootstrap, CPU) | 18:45:55 to 18:50:18 | 4.4 min | – |

Part A took 83 minutes from the first attempt (17:26:51) to the end of the measure, and about 77 minutes of GPU 2:
1.3 GPU hours. GPU 0 was not used, nor any GPU but 2.

**The pass over the corpus**: 1,858,117 texts in 3,781 seconds, 491 texts a second on average, the longest texts
first. Its rate beside the host's load, as observed (the 1-minute load average of a host of 128 processors; from
17:54 sampled every 30 seconds, before that read by hand):

| Time | Texts a second | Load | GPU 2 utilisation |
|---|---:|---|---:|
| 17:32 to 17:40 | 296 | 189 at 17:37:39, 212 at 17:37:48, 256 at 17:38:07 | 53 % at 17:34, 35 % at 17:37 |
| 17:40 to 17:50 | 405 | 98 at 17:42, 116 at 17:45 | not read |
| 17:50 to 18:00 | 463 | 25 to 70, mean 36 (from 17:54) | 63 % |
| 18:00 to 18:10 | 424 | 43 to 63, mean 53 | 56 % |
| 18:10 to 18:20 | 427 | 50 to 91, mean 70 | 52 % |
| 18:20 to 18:30 | 669 | 35 to 63, mean 50 | 36 % |
| 18:30 to 18:36 | 806 | 47 to 64, mean 54 | 11 % |

Within the first five minutes the rate of a half minute fell from 416 to 213 texts a second; at 17:37:39 the load
averages of 1, 5 and 15 minutes read 189, 92 and 58, and at 17:38:07 the first read 256. These are two observations,
and no cause was established. The texts get shorter through the pass, which by itself raises the rate towards the
end. The projection sent after five minutes (the pass ending between 19:09 and
19:52) was undercut: it ended at 18:36.

## 9. Not done, and the evidence

- The arm `vllm034` (documents of 0.34.0), by its condition. What an index built by 0.34.0 gives against one built
  by 0.32.0 was therefore not measured; the figure is of 0.34.0's queries against 0.32.0's documents.
- The held-out split: not read, embedded or scored.
- A second start of 0.34.0 on the queries: the control is two starts of 0.32.0. Two starts of 0.34.0 are compared
  on the 303 public texts by `chronicle/scripts/compare-embedding-runtimes.py`.
- One model, one data type (`bfloat16`), 768 dimensions, exact search over a sample of 3,953 of about 12,400
  sessions. An approximate index, the full archive, other widths and other runtimes than these two were not
  measured.
- Retrieval was not ranked from the 4-byte floats the servers returned. Every embedding arm was ranked from the
  2-byte floats of the harness's layout, documents and queries (`rank.py:64-71`, `:84-97`), as the benchmark's
  other embedding arms are (the random control reads no vectors: `rank.py:49-57`); the 4-byte vectors of the
  queries were used for section 6 only. The two starts of 0.32.0, whose 4-byte vectors differ in 247 of 1,613
  rows, have the same 2-byte files, so the control's zero is the zero of that layout.
- Why a quarter of the short queries have identical vectors on the two runtimes (section 6); what separates the
  server's vectors from the stock arm's (section 4); what made the pass's rate change (section 8).
- No person checked the new grades.
- Beside the measurement, on the managed embedding role (noted by the review of this unit, and older than it):
  the role's `manifest.nativeDimensions` changes what the launcher tells vLLM (`embedding_size`, and whether the
  pooler cuts) without changing the role's generated revision. Not changed here.

Evidence, on the host that ran it and not in the repository: under
`/mnt/jade-locust/pshirshov/ponygirls-embedding-models/r1-runtime-comparison/` the starts' directories (manifest,
configurations, server logs, `start.json` with the version answered and vLLM's logged arguments, `stop.json`), the
scripts of the starts and of the pipeline, the logs and status files of every step, the tables as printed
(`logs/tables.md`), the samples of the host's load and the two diagnostics of section 6; under the benchmark's
private data directory, `runs/r1-runtime/` (vectors with their records, rankings, pool, `results/metrics.json`).
The tables above are printed by `scripts/embedding-benchmark/runtime_comparison.py` from that `metrics.json`, the
ranking files and the queries' vectors.
