# The benchmark of the services' own search: the tuning pool graded by further judges

Unit J2 of the campaign "embedding models". Run on 2026-12-05 (UTC). Aggregates only: no query, no piece, no record,
no id. The grades, the judges' answers and the pool are private, in the benchmark's data directory under
`student/judges/`. The benchmark and its first results are in [benchmark-dataset.md](benchmark-dataset.md) and
[benchmark-results-tuning.md](benchmark-results-tuning.md); the scripts are in `scripts/embedding-benchmark/`.

Marks: **[O]** observed in this unit's runs (the file or log is named, or the figure is of a table below); **[I]**
inferred; **[N]** not done or not known.

## 1. Why, and what was fixed beforehand

The benchmark grades each pair of a query and a passage with one local model, the judge
`Qwen3-30B-A3B-Instruct-2507` (J1). The student embedding model that unit B3 trains has training queries written by
that same model and `Qwen3-Embedding-8B` as its teacher. A review asked whether a gain of a student under J1 can be
a gain toward the judge's family. The owner decided (inbox Q451, Q453, Q454, 2026-12-05) that further local models
grade the same pairs: `Qwen/Qwen3.8-27B` ("does a stronger judge agree") and `mistralai/Mistral-Small-4-119B-2603`
("does another family agree"); local models only.

Fixed before any result of this unit:

- **The rule's verdict stays with J1.** Each further judge gives the same figures beside it; no further judge
  decides anything.
- Reported beside: how often two judges give a pair the same grade, and whether a judge grades what only one arm
  found lower than the other judges do.
- **The judging protocol is the same for every judge** and was not changed: the prompt (`benchmark_eval.JUDGE_PROMPT`,
  identity `1e4258799821a5e1`), one user message and no system message, temperature 0, at most 96 tokens, the grade
  read as the digit of the last "GRADE: d" of the answer. What differs between judges is how the engine loads and
  runs the model (section 2).
- By this unit, before a figure of a further judge was read: both weightings of kappa are given; the relevance
  threshold of the agreement is grade 2 or higher (the benchmark's `RELEVANT_GRADE`); the tables of section 6.
- By the coordinator, before either pass of J3 over the pool was read: **the first pass is J3's grade**; the second
  (J3b) is only for its agreement with itself. And before it was run: a third pass with one sequence at a time
  (J3s) is a measurement of the judge, not a grade of it.

**What the tables are of.** The 13 arms the benchmark had on 2026-12-05: the stock model (`eg2-…`), the October
student (`student-…`, a comparison arm), the reference model (`reference-full`, Qwen3-Embedding-8B) and the random
control. **No arm of unit B3's student is in them [N]**: that unit grades its own arms with what this unit built.

## 2. The judges and their loading options

A judge's loading options are a JSON object with a fixed set of keys (`local_llm.OPTION_KEYS`); a key whose value is
null is not passed to the engine at all. The options of a judge are in `scripts/embedding-benchmark/judge-options/`,
by the model directory's name; `student_judge.py options` copies them into the judge's view
(`student/judges/<key>/options.json`), `grade` reads them there, and each record of a judge's run
(`judge/runs.jsonl` of the view) holds them beside the model's identity. Engine: vLLM 0.32.0 in the harness's own
process, `max_model_len` 8,192 for every judge.

| | J1 `Qwen3-30B-A3B-Instruct-2507` | J2 `Qwen3.8-27B` | J3 `Mistral-Small-4-119B-2603` |
|---|---|---|---|
| Family; size | Qwen; 30 billion, 3 active a token (by its name) | Qwen; 27.8 billion (the brief) | Mistral; 119.4 billion, 8-bit weights (the brief), 6.5 billion active a token (its model card) | Mistral; 24 billion (by its name) |
| Revision | (local copy without one) | `37561816e66b5b9153b1b64c10968c18c1e6f4a0` | `7ecb947bde3885a67436a956c76681660eb32456` | `95a6d26c4bfb886c58daf9d3f7332c857cb27b43` |
| Key of the judge's store | `Qwen__Qwen3-30B-A3B-Instruct-2507-291488752f5d` | `Qwen__Qwen3.8-27B-d71ef06ceff2` | `mistralai__Mistral-Small-4-119B-2603-0025f252900a` |
| `gpus` | 1 | 1 | 2 |
| `gpu_memory_share` | 0.92 | 0.92 | 0.92 |
| `tokenizer_mode` | null | null | `mistral` |
| `config_format` | null | null | `mistral` |
| `load_format` | null | null | `mistral` |
| `limit_mm_per_prompt` | null | `{"image": 0, "video": 0}` | `{"image": 0}` |
| `max_concurrent_sequences` | null | 256 | null |
| `moe_backend` | null | null | `triton` |
| `chat_template_arguments` | null | `{"enable_thinking": false}` | `{"reasoning_effort": "none"}` |
| Weight format that ran | transformers | transformers | its own (`params.json`, `consolidated-*.safetensors`, `tekken.json`) |
| Ran | yes **[O]** | yes **[O]** | yes, with the triton kernels only **[O]** |

- **J1** is loaded as it was before a judge had options: the options are `local_llm.PLAIN_OPTIONS`, and a unit test
  (`test_local_llm.py`) holds the engine's arguments to the text
  `{"model": …, "max_model_len": 8192, "gpu_memory_utilization": 0.92, "seed": 0}` and the chat call's to
  `{"use_tqdm": false}`. In the engine's log of a real load the arguments that differ from the engine's own are
  `max_model_len` and the model's path **[O]** (`j2-judges/logs/sanity-Qwen__Qwen3-30B-A3B-Instruct-2507.log`).
  Its 20,408 grades stay valid.
- **J2** is an image-and-text model with reasoning on by default (its model card; its `config.json` has a vision
  configuration). The limits switch the image and the video input off; `enable_thinking: false` is the switch its
  chat template and its model card name for a direct answer. How it was seen that it answers within 96 tokens **[O]**:
  on the sanity set all 200 answers have a grade, are 114 to 233 characters long, and none holds a thinking block;
  on the tuning pool 18,903 of 18,903 answers have a grade. `max_concurrent_sequences` is in section 3.
- **J3** is an image-and-text model with a reasoning mode chosen per request. `{"image": 0}` switches the image
  input off; `reasoning_effort: none` is the value its model card and its chat template name for a direct answer
  (the engine hands it to the family's tokenizer). Seen **[O]**: 200 of 200 and 18,903 of 18,903 answers have a grade,
  the sanity set's answers are 59 to 164 characters long and none holds a thinking block. Its model card recommends
  a system prompt; the protocol has none for any judge. **A grade of J3 is a grade of "Mistral-Small-4-119B-2603,
  its own weight format, tensor parallelism over two GPUs, MoE backend triton".** Why `triton`: the kernel the
  engine picks by itself for FP8 expert weights on this GPU must be compiled with a cuRAND header that the
  benchmark's CUDA toolkit does not have (section 3). **No run with the default kernel exists to compare with [N].**
- The harness's guard on the GPUs is now: `CUDA_VISIBLE_DEVICES` names exactly as many different GPUs as the
  options ask for, each of 1 to 7; GPU 0 is never taken.
- The identity of a model directory (`local_llm.identity`) is unchanged: the SHA-256 of `config.json` and of
  `model.safetensors.index.json`. It covers the
  transformers configuration and the list of the transformers weight files. It does not cover the weight bytes, nor
  the files a model in its own format is loaded from (J3: `params.json`, `consolidated-*.safetensors`,
  `tekken.json`): for such a model the options, not the identity, say which files were read. The download's record
  (`.fetch/manifest.json` in each downloaded model directory) holds the revision and the verified files.
- What a store of grades is checked for, and what not. A writer (`judge.py`, `judge_parts.py`,
  `student_regrade.py again`) is refused when the directory (a view's `identity.json` and `options.json`) or the
  store's own log (`judge/runs.jsonl`) names another model or other loading options than the writer's
  (`judge.checked_judge`). Grades that reached a store without a record in its log are not covered: `student_judge.py
  view` seeds a new view of the first judge with copied grades and writes no options and no log, so that view
  takes its first loading options unchecked; `student_runs.py adopt` copies the benchmark's grades without the
  log, and that copy, which is no view, takes any model. It is therefore not a fact of every store that it holds
  the grades of one model loaded one way. The final test is planned not to rest on this check: unit B3's
  `student_rule.py final` is to admit a judge's store only if the store's log accounts for every answer of a
  pooled pair it reads (as planned there; not built or checked by this unit).
- The keys `max_concurrent_sequences` and `moe_backend` were added during the runs. A record written before a key
  existed does not hold it (J1's and J2's sanity records and J2's record of the pool lack `moe_backend`; it was
  null, not passed, for both); the views' `options.json` hold every key.

## 3. What was tried and failed

- **J2, first start** (18:08 UTC, GPU 7) **[O]**: the weights loaded (50.13 GiB, 33 s) and the engine then refused to
  start: `ValueError: max_num_seqs (1024) exceeds available Mamba cache blocks (358). Each decode sequence requires
  one Mamba cache block […] Please lower max_num_seqs to at most 358 or increase gpu_memory_utilization`
  (`j2-judges/logs/sanity-Qwen__Qwen3.8-27B.attempt-1.log`). The model keeps a state of its own for each sequence,
  and the engine's own number of concurrent sequences does not fit beside the weights on one 80 GB GPU. The brief's
  list of options did not name this one; the coordinator accepted it as a loading option (it is not protocol):
  `max_concurrent_sequences` (the engine's `max_num_seqs`), 256 for J2, null for the others.
- **J3, own format, the engine's default kernels** (19:48 UTC, GPUs 2 and 7) **[O]**: the configuration parsed, both
  workers loaded the weights (56.22 GiB each, 44 and 46 s), the engine chose "FLASHINFER_CUTLASS Fp8 MoE backend",
  built that kernel with the host's compiler for 13 minutes and failed: `RuntimeError: Engine core initialization
  failed`, caused by `subprocess.CalledProcessError` of `ninja` ("Ninja build failed"): `reduceKernelUtils.cuh:27:10:
  fatal error: curand_kernel.h: No such file or directory`
  (`j2-judges/logs/sanity-mistralai__Mistral-Small-4-119B-2603.attempt-1-own-format.log`). The header is not in the
  CUDA toolkit that the benchmark's `env/python.sh` builds with; neither that script nor the toolkit was changed.
  Compiler processes of the second worker outlived the engine and were stopped by this unit.
- **J3, transformers format of the same directory** (20:08 UTC; `config_format` and `load_format` `hf`, tokenizer
  `mistral`) **[O]**: failed in 214 s before any weight was loaded: `ValueError: No model architectures are
  specified` (vLLM 0.32.0's `Mistral3ForConditionalGeneration` finds no language model for the directory's
  `text_config`). This unit had inferred beforehand that this format would fail at the same kernel; it failed
  earlier and otherwise.
- **J3, own format, `moe_backend: triton`** (20:12 UTC): runs **[O]** ("Using TRITON Fp8 MoE backend"; first load
  418 s with one further kernel that the host compiler did build, later loads 225 to 298 s). One more loading
  option that the brief's list did not name, accepted by the coordinator; null for the other judges.

## 4. The sanity set of public pairs

`judge_sanity.py build` makes 200 pairs from the 411 tracked Markdown files of this repository at commit
`7a5fb7d0eed9239ebdd60ddd46cae863ab37eb54`, read through git: a document is a file with a title (its first line
"# …" outside a code fence); a section is a line "## …" with the text below it up to the next line "# …" or "## …",
and counts when that text has at least 300 characters; its passage is the leading whole lines that fit in 1,200
characters. 100 documents are drawn (seed 20261205) from the 345 with a section that counts (2,370 sections), and
of each one section. A query is "<title>: <heading>". It makes a **related** pair with its own section's passage and
an **unrelated** pair with the passage of the next drawn document that lies in another directory (100 of 100 twins).
The file's SHA-256 is `b8a7689bd372bab356ffd8ffb27c81ad3780cb973cbe2b06c77eb6421768ba09`
(`j2-judges/sanity/pairs.jsonl`, `record.json`).

`judge_sanity.py grade` grades them through the harness's prompt, sampling and parser, without a summary.

**This is a check that the pipeline works with a model and that the model tells the two kinds apart. It is not a
measure of a judge's quality.** A query here is a title, not what a person typed; "related" and "unrelated" are
what the construction says, and no person judged a pair: a section's first lines can say little of its heading, and
a heading can fit a passage of another document. J1 gave 11 unrelated pairs grade 3; this unit read the 11: most of
their queries end in a heading that names no subject ("Verification", "Records", "Scope and identity",
"Step 3 — Report"), which the other document's passage fits by its form. J2 gave 8 of the 11 grade 0, two grade 1
and one grade 2 **[O]**.

| | J1 | J2 | J3 |
|---|---:|---:|---:|
| Answers without a grade, of 200 | 0 | 0 | 0 |
| Mean grade, related | 2.38 | 2.26 | 1.47 |
| Mean grade, unrelated | 0.50 | 0.07 | 0.45 |
| Related pairs by grade 0, 1, 2, 3 | 11, 12, 5, 72 | 16, 10, 6, 68 | 17, 25, 52, 6 |
| Unrelated pairs by grade 0, 1, 2, 3 | 73, 15, 1, 11 | 95, 3, 2, 0 | 70, 16, 13, 1 |
| Related graded above its twin, of 100 | 75 | 84 | 67 |
| Related equal to its twin; below it | 22; 3 | 15; 1 | 21; 12 |
| **A second run with the same options: grades the same, of 200** | 199 | 199 | **159** |
| The same: answer texts the same, of 200 | 199 | 177 | 66 |
| Pairs a second (the engine's first call) | 94.4 | 18.4 | 52.9 |
| Load time, seconds | 149 | 263 | 418 |

**[O]** `j2-judges/sanity/<model directory name>.json` and `….repeat.json` (J1: its second run and, as the repeat,
its first: related 2.39, load 132 s. J2's repeat: related 2.25, unrelated 0.07, above its twin 83, load 192 s.
J3's repeat: related 1.53, unrelated 0.42, above 69, below 8, load 255 s).

**On this set J3's batched runs do not repeat each other, and its runs with one sequence at a time do [O].** Of its 41
grades that differ between the two runs, 37 moved by one grade and 4 by two; 186 of 200 are on the same side of
grade 2. With `max_concurrent_sequences` 1 (a scratch copy of its options, `j2-judges/env/mistral-one-sequence.json`;
4.6 and 4.8 pairs a second) two runs gave the same 200 grades and the same 200 answer texts: related 1.47, unrelated 0.39,
related above its twin 66, equal 29, below 5; against the two batched runs these grades are the same for 151 and
149 of 200. So J3's answers under the batched protocol are not repeated exactly, far less than J1's or J2's, and under the
one-sequence protocol they were repeated on this set. **Not known [N]:** why. No run varied only the pairs that
share a batch with a pair, and none separates the engine, the model's routing (128 experts chosen per token), its
8-bit weights or the triton kernels. On the order of the twins J3 is the weakest of the three: it grades 12 related pairs below their
twins (8 in the repeat, 5 with one sequence at a time) against J1's 3 and J2's 1, and it gives a related pair grade 2
where the others give 3. This unit read its 12 pairs "below": the answers are coherent, and several call an
unrelated passage relevant for words it shares with the title.

## 5. The tuning pool graded by each judge

The pairs are those of the benchmark's tuning run as it was on 2026-12-05 18:02 UTC: its 13 arms and its pool of
**18,903 pairs** (R 2,388, T 10,003, H 6,512). J1's store held 20,408 grades then: these and 1,505 that only the
smoke run pooled (unit B3 has since graded its own arms' pairs into it: 39,265 grades and 37 arms in its run at
22:20 UTC **[O]**; a pair keeps the grade it has). The further judges graded the tuning pool only. No held-out query
is in any of this.

Unit B3 adds arms to its copy of the run, and a pool grows with the arms. So the judges grade a **frozen run**:
`student_judge.py freeze` copied the 56 ranking and pool files of `student/runs/tuning` to
`student/judges/frozen-runs/tuning-13arms` with the SHA-256 of each (`frozen.json`), the tables, queries and vectors
by links; before the copy the 56 files of the unit's run and of the benchmark's `runs/tuning` had the same digests
**[O]**. What is copied, and fixed by the list of digests: the rankings and the pool. What is linked, and not fixed by
it: the corpus tables (`chronicle`, `haystack`), `queries`, `vectors` and `prepare.json`, which `measure.py` reads
through the links; a change of one of those live files would change what a view reads without failing the check. A view is made of a frozen run, and a frozen run is graded, only while its files are those of its list. A
store of grades is of a judge, not of a run: unit B3's later grading of its grown pool by the same judge finds
these grades.

| | J1 | J2 | J3 | J3b (J3's second pass) | J3s (J3, one sequence at a time) |
|---|---:|---:|---:|---:|---:|
| Pairs sent to the model | (graded by unit B1; 20,408 in the store) | 18,903 | 18,903 | 18,903 | 18,903 |
| Answers without a grade | 0 | 0 | 0 | 0 | 2 (each answer one character long) |
| Load, seconds | 189 and 181 (two runs of B1) | 191 | 298 | 295 | 225 |
| Grading, seconds | 161 and 29 | 1,095 | 131 | 128 | 4,287 |
| Pairs a second | about 100 | 17.3 | 145 | 148 | 4.4 |
| Longest prompt in the model's tokens (bound 8,096) | 2,072 | 2,125 | 2,130 | 2,130 | 2,130 |

**[O]** the records in `judge/runs.jsonl` of each view; J1's from the benchmark's `judge/runs.jsonl`.

**J3b and J3s are measurements of the judge J3, not grades of it.** J3b is a second grading of the same 18,903
pairs by J3 with the same options; J3s a third with `max_concurrent_sequences` 1 and otherwise the same options, so
that no pair shares a batch with another. J3's grade for these tables is its first pass, as fixed before any pass
was read. Where the three stores are, since the second part of this unit (section 10) made the one-sequence
protocol J3's own: the one-sequence pass in the judge's own store, `student/judges/<J3's key>/` (it was made in
`student/judges/one-sequence/`); the batched first pass in `student/judges/batched/judges/<key>/` (it was made in
the judge's own place); the second batched pass in `student/judges/second-pass/judges/<key>/`. All are private.

`measure.py` then ran unchanged on each view. For J1 the frozen run measures to the benchmark's `metrics.json`
exactly, the run's name apart **[O]**.

## 6. Results

All figures are points of a 0 to 100 scale, as in the benchmark's results; a difference is to eg2-768 over the same
queries with the 95 % interval of the paired bootstrap (10,000 resamples, seed 20261205). Slice S has no grades: its
column is the same under every judge and is given once, with J1. The number of queries differs between judges
because a query whose pool has nothing above grade 0 under a judge has no nDCG under that judge. J3b and J3s are
J3's second pass and its pass with one sequence at a time (section 5). **The tables of this section are of the
stores as they were at the end of the first part** (2026-12-05 22:17 UTC), when two pairs of J3s had no grade;
section 9 says what the same command gives on the stores as they are since the second part.

### 6.1 The headline differences

**J1: difference to eg2-768 (95 % interval); number of queries in the heading**

| Arm | R+T nDCG@10 (216) | S recall@10 of the target (1219) | H nDCG@10 (143) |
|---|---:|---:|---:|
| eg2-768, value | 45.75 | 68.66 | 31.48 |
| eg2-512 | -0.76 (-2.03 to +0.44) | -1.72 (-2.87 to -0.66) | -2.05 (-3.61 to -0.57) |
| eg2-256 | -3.07 (-5.04 to -1.18) | -4.02 (-5.66 to -2.38) | -3.03 (-6.25 to +0.12) |
| eg2-128 | -11.86 (-14.51 to -9.24) | -18.70 (-21.25 to -16.24) | -1.24 (-5.67 to +3.28) |
| eg2-256>768 | -0.01 (-0.11 to +0.06) | -0.08 (-0.25 to +0.00) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | -0.80 (-1.70 to +0.07) | -1.97 (-3.04 to -0.98) | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | -2.92 (-4.81 to -1.06) | -5.25 (-7.05 to -3.53) | -3.03 (-6.25 to +0.12) |
| student-768 | +3.33 (+0.80 to +5.92) | +2.38 (+0.25 to +4.59) | +16.61 (+12.37 to +20.96) |
| student-512 | +2.98 (+0.25 to +5.78) | +0.90 (-1.23 to +3.04) | +14.91 (+10.36 to +19.55) |
| student-256 | +2.25 (-0.55 to +5.14) | -0.66 (-2.95 to +1.56) | +14.71 (+9.83 to +19.81) |
| student-128 | -0.29 (-3.23 to +2.69) | -8.20 (-10.66 to -5.82) | +18.68 (+13.05 to +24.41) |
| reference-full | +14.60 (+10.96 to +18.18) | +4.59 (+2.13 to +7.05) | +18.14 (+12.45 to +23.93) |
| random | -40.05 (-43.80 to -36.30) | -68.17 (-70.71 to -65.55) | -29.40 (-34.44 to -24.54) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

**Primary measure, R+T nDCG@10, by judge: difference to eg2-768 (95 % interval); number of queries in the heading**

| Arm | J1 (216) | J2 (207) | J3 (215) | J3b (215) | J3s (214) |
|---|---:|---:|---:|---:|---:|
| eg2-768, value | 45.75 | 40.52 | 37.17 | 37.40 | 37.67 |
| eg2-512 | -0.76 (-2.03 to +0.44) | -1.22 (-2.41 to -0.06) | +0.31 (-0.83 to +1.44) | +0.07 (-1.10 to +1.23) | -0.21 (-1.38 to +0.88) |
| eg2-256 | -3.07 (-5.04 to -1.18) | -4.25 (-6.27 to -2.29) | -2.24 (-3.89 to -0.63) | -2.42 (-4.13 to -0.72) | -1.80 (-3.57 to -0.05) |
| eg2-128 | -11.86 (-14.51 to -9.24) | -14.48 (-17.22 to -11.74) | -8.64 (-11.17 to -6.22) | -9.24 (-11.76 to -6.81) | -8.46 (-11.06 to -5.99) |
| eg2-256>768 | -0.01 (-0.11 to +0.06) | -0.06 (-0.17 to +0.02) | -0.05 (-0.12 to +0.00) | -0.06 (-0.13 to +0.00) | -0.06 (-0.14 to -0.00) |
| eg2-128>768 | -0.80 (-1.70 to +0.07) | -1.10 (-1.97 to -0.29) | -0.92 (-1.77 to -0.13) | -0.92 (-1.79 to -0.11) | -1.12 (-2.00 to -0.29) |
| eg2-128>256 | -2.92 (-4.81 to -1.06) | -4.76 (-6.72 to -2.88) | -2.17 (-3.81 to -0.57) | -2.36 (-4.07 to -0.69) | -2.00 (-3.74 to -0.25) |
| student-768 | +3.33 (+0.80 to +5.92) | +5.29 (+2.03 to +8.57) | +4.00 (+1.70 to +6.30) | +3.58 (+1.25 to +5.93) | +2.73 (+0.33 to +5.11) |
| student-512 | +2.98 (+0.25 to +5.78) | +4.42 (+1.18 to +7.67) | +3.78 (+1.35 to +6.18) | +3.28 (+0.84 to +5.74) | +2.12 (-0.33 to +4.56) |
| student-256 | +2.25 (-0.55 to +5.14) | +1.22 (-2.11 to +4.55) | +2.31 (-0.27 to +4.89) | +1.96 (-0.66 to +4.59) | +1.44 (-1.07 to +3.88) |
| student-128 | -0.29 (-3.23 to +2.69) | -2.43 (-5.84 to +1.05) | -0.27 (-3.06 to +2.51) | -0.52 (-3.33 to +2.27) | -1.01 (-3.68 to +1.70) |
| reference-full | +14.60 (+10.96 to +18.18) | +17.00 (+12.87 to +21.27) | +10.13 (+6.83 to +13.46) | +9.92 (+6.59 to +13.24) | +9.24 (+6.04 to +12.46) |
| random | -40.05 (-43.80 to -36.30) | -39.74 (-43.70 to -35.79) | -30.41 (-33.33 to -27.53) | -30.60 (-33.49 to -27.70) | -30.77 (-33.64 to -27.91) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

**Guard measure, H nDCG@10, by judge: difference to eg2-768 (95 % interval); number of queries in the heading**

| Arm | J1 (143) | J2 (97) | J3 (126) | J3b (129) | J3s (130) |
|---|---:|---:|---:|---:|---:|
| eg2-768, value | 31.48 | 36.17 | 27.75 | 26.53 | 26.12 |
| eg2-512 | -2.05 (-3.61 to -0.57) | -3.60 (-6.94 to -0.45) | -3.34 (-5.43 to -1.30) | -3.13 (-5.30 to -0.94) | -2.64 (-4.67 to -0.82) |
| eg2-256 | -3.03 (-6.25 to +0.12) | -3.22 (-9.19 to +2.78) | -2.57 (-6.26 to +1.07) | -2.65 (-6.22 to +0.95) | -1.72 (-4.80 to +1.27) |
| eg2-128 | -1.24 (-5.67 to +3.28) | -7.21 (-13.86 to -0.66) | -0.62 (-5.17 to +3.89) | +0.59 (-3.78 to +5.05) | -0.24 (-4.49 to +3.91) |
| eg2-256>768 | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |
| eg2-128>768 | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |
| eg2-128>256 | -3.03 (-6.25 to +0.12) | -3.22 (-9.19 to +2.78) | -2.57 (-6.26 to +1.07) | -2.65 (-6.22 to +0.95) | -1.72 (-4.80 to +1.27) |
| student-768 | +16.61 (+12.37 to +20.96) | +16.87 (+10.40 to +23.74) | +15.78 (+11.67 to +19.92) | +16.82 (+12.70 to +21.08) | +19.29 (+15.21 to +23.54) |
| student-512 | +14.91 (+10.36 to +19.55) | +15.87 (+8.83 to +23.31) | +16.33 (+11.86 to +20.93) | +17.74 (+13.25 to +22.33) | +18.37 (+14.17 to +22.64) |
| student-256 | +14.71 (+9.83 to +19.81) | +13.04 (+6.17 to +20.16) | +15.94 (+11.28 to +20.66) | +17.85 (+12.97 to +22.73) | +18.75 (+14.22 to +23.29) |
| student-128 | +18.68 (+13.05 to +24.41) | +11.14 (+4.04 to +18.26) | +18.32 (+13.44 to +23.33) | +20.52 (+15.58 to +25.53) | +21.51 (+16.70 to +26.31) |
| reference-full | +18.14 (+12.45 to +23.93) | +22.38 (+13.23 to +31.45) | +17.21 (+11.35 to +23.09) | +19.59 (+13.92 to +25.33) | +20.52 (+14.36 to +26.70) |
| random | -29.40 (-34.44 to -24.54) | -34.48 (-42.16 to -27.03) | -25.87 (-30.94 to -20.85) | -23.96 (-29.02 to -19.07) | -23.94 (-29.09 to -19.13) |
| baseline against itself | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) | +0.00 (+0.00 to +0.00) |

| | J1 | J2 | J3 | J3b | J3s |
|---|---|---|---|---|---|
| Pairs without a grade, of 18,903 | 0 | 0 | 0 | 0 | 2 |
| Queries without nDCG: R+T (of 216), H (of 170) | 0, 27 | 9, 73 | 1, 44 | 1, 41 | 0 (of 214: 2 queries are left out for an ungraded pair), 40 |
| Widths: the three conditions hold first for | no arm | no arm | no arm | no arm | no arm |
| Two-stage arms: the three conditions hold first for | eg2-256>768 | eg2-256>768 | eg2-256>768 | eg2-256>768 | eg2-256>768 |
| Primary and confirming disagree for | eg2-128>768 | no arm | eg2-512, eg2-128>768 | eg2-512, eg2-128>768 | eg2-512 |

The last three lines are what the benchmark's rule would give by each column's grades. **Only J1's column is the
rule's verdict**; J2 and J3 are beside it, and J3b and J3s show what J3's own variation does to J3's column.

### 6.2 Each judge's grades, and the agreement of judges

**Each judge's grades of the pool**

| Judge | Pairs | Without a grade | Grade 0 | Grade 1 | Grade 2 | Grade 3 | Mean grade | Grade 2 or higher |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| J1 | 18903 | 0 | 10362 | 4360 | 796 | 3385 | 0.852 | 0.221 |
| J2 | 18903 | 0 | 13310 | 3190 | 744 | 1659 | 0.511 | 0.127 |
| J3 | 18903 | 0 | 11383 | 5326 | 1791 | 403 | 0.535 | 0.116 |
| J3b | 18903 | 0 | 11385 | 5334 | 1774 | 410 | 0.535 | 0.116 |
| J3s | 18903 | 2 | 11366 | 5338 | 1791 | 406 | 0.536 | 0.116 |

**Agreement of each pair of judges, over the pairs both graded**

| Judges | Pairs of | Pairs | Same grade | Same side of grade 2 | Kappa, linear weights | Kappa, quadratic weights |
|---|---|---:|---:|---:|---:|---:|
| J1, J2 | all | 18903 | 0.677 | 0.855 | 0.525 | 0.615 |
| J1, J2 | R+T | 12391 | 0.567 | 0.792 | 0.470 | 0.562 |
| J1, J2 | H | 6512 | 0.887 | 0.974 | 0.314 | 0.354 |
| J1, J3 | all | 18903 | 0.637 | 0.842 | 0.481 | 0.572 |
| J1, J3 | R+T | 12391 | 0.508 | 0.774 | 0.397 | 0.490 |
| J1, J3 | H | 6512 | 0.881 | 0.973 | 0.428 | 0.494 |
| J2, J3 | all | 18903 | 0.664 | 0.873 | 0.451 | 0.552 |
| J2, J3 | R+T | 12391 | 0.535 | 0.813 | 0.377 | 0.481 |
| J2, J3 | H | 6512 | 0.909 | 0.986 | 0.296 | 0.345 |
| J3, J3b | all | 18903 | 0.977 | 0.994 | 0.967 | 0.976 |
| J3, J3b | R+T | 12391 | 0.976 | 0.991 | 0.969 | 0.977 |
| J3, J3b | H | 6512 | 0.980 | 0.998 | 0.888 | 0.901 |
| J3, J3s | all | 18901 | 0.837 | 0.944 | 0.759 | 0.822 |
| J3, J3s | R+T | 12389 | 0.777 | 0.917 | 0.713 | 0.785 |
| J3, J3s | H | 6512 | 0.951 | 0.994 | 0.727 | 0.766 |
| J3b, J3s | all | 18901 | 0.837 | 0.944 | 0.758 | 0.821 |
| J3b, J3s | R+T | 12389 | 0.777 | 0.917 | 0.713 | 0.784 |
| J3b, J3s | H | 6512 | 0.951 | 0.994 | 0.729 | 0.762 |

"Same side" is the share of pairs that both judges grade 2 or higher, or both lower. Kappa is Cohen's, with the
disagreement of two grades weighted by their distance (linear) or its square (quadratic).

### 6.3 What only one arm found

A pair "of exactly one arm" is in the top list of that arm and of no other of the 13; a pair "of one model" is only
in lists of arms of that model (`eg2`, `student`, `reference`, `random`). Mean grades, over the pairs every judge
graded.

**Pairs that the top list of exactly one arm holds, by that arm; pairs of all: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade | J3b mean grade | J3s mean grade |
|---|---:|---:|---:|---:|---:|---:|---:|
| eg2-768 | 4 | 4 | 1.500 | 1.000 | 1.250 | 1.250 | 1.250 |
| eg2-512 | 330 | 330 | 1.045 | 0.664 | 0.688 | 0.691 | 0.691 |
| eg2-256 | 84 | 84 | 1.262 | 0.786 | 0.762 | 0.762 | 0.893 |
| eg2-128 | 1735 | 1735 | 0.733 | 0.352 | 0.512 | 0.506 | 0.509 |
| eg2-256>768 | 1 | 1 | 1.000 | 2.000 | 1.000 | 1.000 | 1.000 |
| eg2-128>768 | 133 | 133 | 1.271 | 0.594 | 0.880 | 0.872 | 0.805 |
| eg2-128>256 | 76 | 76 | 1.211 | 0.487 | 0.908 | 0.882 | 0.868 |
| student-768 | 316 | 316 | 1.212 | 0.699 | 0.763 | 0.769 | 0.744 |
| student-512 | 234 | 234 | 1.137 | 0.615 | 0.799 | 0.782 | 0.731 |
| student-256 | 489 | 489 | 1.215 | 0.618 | 0.671 | 0.677 | 0.716 |
| student-128 | 1253 | 1253 | 1.044 | 0.508 | 0.652 | 0.648 | 0.662 |
| reference-full | 2285 | 2285 | 1.326 | 0.930 | 0.780 | 0.780 | 0.775 |
| random | 3752 | 3750 | 0.130 | 0.016 | 0.112 | 0.113 | 0.114 |
| held by more than one | 8211 | 8211 | 0.980 | 0.627 | 0.606 | 0.606 | 0.607 |
| every pair | 18903 | 18901 | 0.852 | 0.511 | 0.535 | 0.535 | 0.536 |

**Pairs that only the arms of one model hold, by that model; pairs of R+T: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade | J3b mean grade | J3s mean grade |
|---|---:|---:|---:|---:|---:|---:|---:|
| eg2 | 4022 | 4022 | 1.188 | 0.658 | 0.781 | 0.779 | 0.788 |
| random | 2159 | 2157 | 0.215 | 0.025 | 0.186 | 0.187 | 0.189 |
| reference | 1659 | 1659 | 1.741 | 1.254 | 1.030 | 1.029 | 1.024 |
| student | 3064 | 3064 | 1.407 | 0.827 | 0.873 | 0.873 | 0.857 |
| held by more than one | 1487 | 1487 | 1.720 | 1.353 | 1.038 | 1.038 | 1.062 |
| every pair | 12391 | 12389 | 1.211 | 0.753 | 0.764 | 0.764 | 0.765 |

**Pairs that only the arms of one model hold, by that model; pairs of H: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade | J3b mean grade | J3s mean grade |
|---|---:|---:|---:|---:|---:|---:|---:|
| eg2 | 1410 | 1410 | 0.069 | 0.016 | 0.038 | 0.034 | 0.036 |
| random | 1593 | 1593 | 0.014 | 0.004 | 0.011 | 0.013 | 0.013 |
| reference | 626 | 626 | 0.227 | 0.072 | 0.118 | 0.121 | 0.117 |
| student | 980 | 980 | 0.236 | 0.052 | 0.146 | 0.147 | 0.156 |
| held by more than one | 1903 | 1903 | 0.323 | 0.108 | 0.188 | 0.189 | 0.190 |
| every pair | 6512 | 6512 | 0.170 | 0.051 | 0.099 | 0.100 | 0.101 |

## 7. What the figures do and do not show

**What each further judge is, and how far it can be trusted.** J2 (`Qwen3.8-27B`) is a newer model of J1's own family.
On the sanity set it tells the two kinds apart best of the judges (84 of 100 related pairs above their twins, 1 below;
unrelated pairs at a mean of 0.07) and repeats its grades (199 of 200). It is the strictest reader of the pool (mean
grade 0.51 against J1's 0.85). It answers "does a stronger judge agree"; being of the family, it says nothing on the
family question. J3 (`Mistral-Small-4-119B-2603`) is of another family. On the one check of judging that this unit has, the order of
the sanity set's twins, it is the weakest of the three: one sequence at a time 66 related pairs above their twins and
5 below (batched 67 and 12), against J1's 75 and 3 and J2's 84 and 1; that set tests the pipeline and a construction,
not the judging of the private task. On the repeat of that set it is not weaker one sequence at a time (200 of 200
grades the same, where J1 and J2 give 199 of 200) and much weaker batched (159 of 200). On the pool its two batched passes agree on 97.7 % of the pairs (kappa 0.97)
and move an arm's primary difference by at most 0.60 points; but its pass with one sequence at a time agrees with
either of them on 83.7 % only (kappa 0.76 linear, 0.82 quadratic) and moves a student arm's primary difference by up
to 1.7 points and a guard difference by up to 3.5 (section 6.1: J3, J3b, J3s). **Measured: J3's batched answers are not
repeated exactly, and its batched and its one-sequence protocol give one pair in six another grade. Not known [N]:**
why; no run varied only the pairs that share a batch, and none separates the engine, the routing, the 8-bit weights
or the kernels. It gives grade 3 to 403 of 18,903 pairs. How far its figure for a difference can be trusted was not
measured: no repeat here measures a judge's precision on the private task, and none of the judges was checked against
a person's grades **[N]**.

What the tables show **[O]**:

1. **The reading of the rule is the same by every judge's grades.** No shorter width of the stock model holds the
   three conditions under J2 or J3 either (nor under J3b or J3s), and the first two-stage arm that holds them is
   eg2-256>768 under each. (The verdict is J1's; this says only that no further judge would have given another.)
2. **The loss of shorter vectors is seen by every judge** at 256 dimensions (−3.07, −4.25, −2.24 on R+T; each interval
   lies below zero) and at 128 (−11.86, −14.48, −8.64). At 512 the judges differ in sign (−0.76, −1.22, +0.31) and
   only J2's interval excludes zero.
3. **The October student's gain over the stock model is not J1's alone and not the Qwen judges' alone.** At 768 and
   512 dimensions it is above the stock model on R+T under each judge with an interval above zero (+3.33, +5.29,
   +4.00; +2.98, +4.42, +3.78), at 256 not distinguishable from it under any (+2.25, +1.22, +2.31), at 128 at or below
   it (−0.29, −2.43, −0.27; every interval includes zero). On H it is 15.8 to 16.9 points above at 768 under each.
   J3's pass with one sequence at a time gives less on R+T (+2.73 at 768, interval above zero; +2.12 at 512, interval
   −0.33 to +4.56) and more on H (+19.29 at 768): between J3's passes the gain at 768 on R+T goes from +2.73
   to +4.00, and it is above zero under every column. The pairs that only the student's arms found on R+T have a higher mean grade
   than those that only the stock model's arms found, under each judge: by 0.22 (J1), 0.17 (J2) and 0.09 (J3) of a
   grade.
4. **On R+T the reference model's lead is smaller under the judge of the other family, and so are the other large R+T
   differences cited here; the student's gains are not.**
   reference-full is +14.60, +17.00 and +10.13 above the stock model on R+T (+9.92 and +9.24 under J3b and J3s). J3's
   figure is 0.69 of J1's; J3's loss of eg2-128 is 0.73 of J1's and its distance of the random control 0.76 of J1's.
   Not every difference shrinks under J3: the October student's R+T gain at 768 is +3.33 under J1 and +4.00 under
   J3, and its H gain at 768 is +16.61 under J1 and +19.29 under J3's pass with one sequence at a time (+15.78 under
   its batched pass). The tables do not show that J3 shrinks differences uniformly, and a narrower distribution of
   grades is not shown to be the cause; among the R+T rows that shrink, the Qwen embedding model's is not singled out. Beside it: the pairs that only the reference model found on R+T are graded
   above those that only the stock model found by 0.55 (J1), 0.60 (J2) and 0.25 (J3) of a grade, or, as multiples of
   each judge's mean grade of the R+T pool, 1.44, 1.67 and 1.35 for the reference's pairs against 0.98, 0.88 and 1.02
   for the stock model's and 1.16, 1.10 and 1.14 for the student's. By this count the two Qwen judges grade what only
   the Qwen embedding model found higher, against the rest of the pool, than the Mistral judge does; for what only the
   student found the three judges are close.
5. **Two judges give a pair the same grade about two times in three** (0.64 to 0.68), put it on the same side of grade
   2 for 84 to 87 % of the pairs, with kappa 0.45 to 0.53 (linear weights) and 0.55 to 0.62 (quadratic). The two Qwen
   judges agree with each other a little more than either does with J3 by kappa (0.53 against 0.48 and 0.45), not by
   the side of the threshold (J2 and J3: 0.87). J3 agrees with its own second batched pass at 0.97 and with its pass
   of one sequence at a time at 0.76 (same grade for 83.7 % of the pairs): J3 differs from J3 run otherwise by about
   half of what it differs from another judge. On H nearly nine pairs in ten have the same grade under two judges
   because most are graded 0 by all, and kappa there is low (0.30 to 0.49): the judges agree on what is unrelated and
   much less on which few records are useful.
6. **The judges differ in strictness, J1 being the most lenient.** Grade 2 or higher: 22.1 %, 12.7 % and 11.6 % of the
   pairs; grade 3: 3,385, 1,659 and 403 pairs. The values of nDCG and the number of queries that have one follow (H:
   143, 97 and 126 of 170 queries), so a difference under one judge is over other queries than under another, and the
   intervals on H are wider under J2 (for student-768: 13.3 points against J1's 8.6).

What they do not show:

- **An agreement of judges is not a proof of either.** No person graded a pair. Language models can share an error
  (taking a passage for relevant by its form or by words it shares with the query, which the sanity set shows in J1
  and in J3). Where the judges agree on a difference, it is a difference that three readers of one prompt see; where
  they differ, the tables do not say which is right.
- **J2 is of J1's family.** Its agreement with J1 says nothing on whether a judge favours its family; only J3 can
  speak to that, and J3 is the weakest judge here.
- **Nothing on unit B3's student [N].** The review's question is about a student whose training queries J1's model
  wrote and whose teacher is a Qwen embedding model. Its arms are not among the 13. What this unit leaves for it: the
  judges' stores and options, and three sizes to read its figures against: between judges the primary difference of
  one arm moves by about 2 to 7 points here (student-768 from +3.33 to +5.29, student-128 from −0.27 to −2.43,
  reference-full from +10.13 to +17.00); J3 against itself by up to 0.6 between two batched passes and by up to 1.7
  between a batched pass and one sequence at a time; and the interval of one difference under one judge is about 5 to
  7 points wide for a student arm.
- **An interval is of one judge's grades.** It is the bootstrap over queries; it holds nothing of the variation
  between judges or of a judge's own noise.
- One prompt, temperature 0, one run a judge (J3 three); the tuning split only; no held-out query was read.
- J3 as it ran: its own weight format, two GPUs, the triton kernels; whether the default kernel would grade otherwise
  is not known **[N]**. Whether J3 with one sequence at a time repeats itself on the pool as it does on the sanity set
  (200 of 200) was not run **[N]**: the pool has one such pass.

**Open for the final test (the coordinator's and the owner's decision, not made here).** The judges' protocol of the
final test is fixed beforehand. For J3 the facts are: batched, it grades 145 pairs a second, its two passes gave 2.3 % of the pairs another grade, and a batched pass
and the one-sequence pass 16.3 %; one sequence at a time, it grades 4.4 pairs a second (18,903 pairs in 71
minutes on two GPUs), gave the same 200 grades twice on the sanity set, and left 2 of 18,903 answers without a grade
(the batched passes none).

## 8. Times and GPU hours

| Started (UTC) | Run (its log and status file in `j2-judges/logs/`, with the model directory's name for the label) | GPUs | Seconds | |
|---|---|---|---:|---|
| 17:59:50 | sanity-J1.run-1 | 7 | 144 | ended 0 |
| 18:08:14 | sanity-J2.attempt-1 | 7 | 284 | failed (exit 1) |
| 18:13:50 | sanity-J2 | 7 | 289 | ended 0 |
| 18:19:08 | sanity-repeat-J2 | 7 | 216 | ended 0 |
| 18:22:45 | grade-J2 | 7 | 1299 | ended 0 |
| 18:44:33 | sanity-J1 | 7 | 163 | ended 0 |
| 19:48:32 | sanity-J3.attempt-1-own-format | 2 and 7 | 1098 | failed (exit 1) |
| 20:08:39 | sanity-J3.attempt-2-transformers-format | 2 and 7 | 214 | failed (exit 1) |
| 20:12:33 | sanity-J3 | 2 and 7 | 434 | ended 0 |
| 20:20:12 | sanity-repeat-J3 | 2 and 7 | 270 | ended 0 |
| 20:27:23 | grade-pass-1-J3 | 2 and 7 | 443 | ended 0 |
| 20:34:47 | grade-pass-2-J3 | 2 and 7 | 437 | ended 0 |
| 20:42:08 | sanity-one-sequence-1-J3 | 2 and 7 | 355 | ended 0 |
| 20:48:03 | sanity-one-sequence-2-J3 | 2 and 7 | 314 | ended 0 |
| 20:58:38 | grade-one-sequence-J3 | 2 and 7 | 4525 | ended 0 |

15 runs on a GPU, 5.16 GPU hours in all (seconds times the number of GPUs), of which 0.81 in runs that failed.
`measure.py` (about 3 minutes a view) and the tables ran without a GPU. **[O]** the status files.

## 9. How it was run

- Options, a judge's view and the grading: `student_judge.py freeze | view --from <run directory> | options | grade`,
  then `measure.py --data-dir <view>`; the tables of section 6: `judges_tables.py --run tuning-13arms --slices R,T,H
  --views J1=<view>,J2=<view>,… --groups eg2=eg2,student=student,reference=reference,random=random --tables
  headline,grades,agreement,arms,groups` (run again after the stores were moved and the script changed in the
  second part: the same tables **[O]**).
- **Which cut each table is of.** `judges_tables.py` reads a pair's last answer in a store. The tables of section 6
  are of the stores at the end of the first part (their output is kept as `j2-judges/tables/judges.md`); the tables
  of section 10 are of the stores at the end of the second part. In the second part the two pairs of J3s that had
  no grade were asked again and both got grade 0 (section 10.2), so the command above on today's stores gives
  other figures for J3s than section 6 has (`j2-judges/tables/judges-todays-stores.md`; J3s' measures recomputed in
  a scratch copy of its view, the view's own results left as they were) **[O]**. The headline figures, the grades
  and the agreement of J1, J2, J3 and J3b with one another are the same in both cuts, and so is J3s' H column. In
  section 6.3 a mean is over the pairs every judge graded: two more pairs count today, and the means of the rows
  that hold them (the random control's pairs, every pair) move by at most 0.001 for every judge. What else differs:

  | J3s | Section 6: the first part's end | Today's stores |
  |---|---:|---:|
  | Pairs without a grade; pairs of grade 0 (section 6.2) | 2; 11,366 | 0; 11,368 |
  | Pairs it graded with another judge (the agreement rows; the shares are the same but J3b, J3s kappa linear 0.758, now 0.759) | 18,901 | 18,903 |
  | R+T queries with a value (section 6.1) | 214 | 216 |
  | eg2-768, value | 37.67 | 37.75 |
  | eg2-512 | -0.21 (-1.38 to +0.88) | -0.18 (-1.29 to +0.92) |
  | eg2-256 | -1.80 (-3.57 to -0.05) | -1.72 (-3.45 to +0.03) |
  | eg2-128 | -8.46 (-11.06 to -5.99) | -8.42 (-10.92 to -6.01) |
  | eg2-256>768 | -0.06 (-0.14 to -0.00) | the same |
  | eg2-128>768 | -1.12 (-2.00 to -0.29) | -1.11 (-1.99 to -0.25) |
  | eg2-128>256 | -2.00 (-3.74 to -0.25) | -1.91 (-3.60 to -0.18) |
  | student-768 | +2.73 (+0.33 to +5.11) | +2.84 (+0.50 to +5.25) |
  | student-512 | +2.12 (-0.33 to +4.56) | +2.25 (-0.12 to +4.71) |
  | student-256 | +1.44 (-1.07 to +3.88) | +1.57 (-0.86 to +4.04) |
  | student-128 | -1.01 (-3.68 to +1.70) | -0.92 (-3.58 to +1.81) |
  | reference-full | +9.24 (+6.04 to +12.46) | +9.31 (+6.15 to +12.40) |
  | random | -30.77 (-33.64 to -27.91) | -30.91 (-33.73 to -27.96) |

  With today's stores the interval of eg2-256 under J3s reaches zero (+0.03) where section 6 has it below (−0.05).
  What the rule's conditions would give by J3s' grades is the same in both cuts.
- The launchers (the GPU guard on `nvidia-smi`, logs, status files) and every log are under
  `/mnt/jade-locust/pshirshov/ponygirls-embedding-models/j2-judges/` (`env/`, `logs/`, `sanity/`, `tables/`).
- What other users of the harness must change: `judge.py` takes `--options <file>`; `student_judge.py view` takes
  `--from <run directory>`; `local_llm.LocalModel` takes the options as its second argument (the three writers of
  queries, `write_queries.py`, `final_prepare.py` and `student_queries.py`, pass `local_llm.PLAIN_OPTIONS`). In
  the second part the callers that still used the old forms were brought to these (section 10.2).

## 10. Second part: the student unit's tuning runs by the three judges

Unit B3 trained six checkpoints (recipes K, LK and LK128, seeds 1 and 2), scored them at four widths on its copy
of the tuning run and on its reserved run, and chose one (LK, seed 1; recorded once, at 22:11:08Z, in
`student/choice.json`); its report is [student-results-tuning.md](student-results-tuning.md). Every grade behind
that choice is J1's, and J1's model also wrote the student's training queries: that report's first caveat. This
section gives the same figures by J2's and J3's grades.

### 10.1 Declared before any of it was run

1. **The choice does not change**, whatever these columns say. The rule's verdict and the choice are J1's, fixed
   before the runs. The other columns stand beside them.
2. **The judges' protocols.** J2 with its recorded options, as in section 2. **J3 one sequence at a time**
   (`max_concurrent_sequences` 1; its other options as in section 2), here and in the final test. The reason given when this
   was declared: batched, its answers are not repeated exactly (section 5: two batched passes agree on 97.7 % of the
   first pool's pairs, a batched pass and the one-sequence pass on 83.7 %), and one at a time it had repeated every
   answer of the sanity set, so that a grade was expected to be a property of the pair. **That expectation did not
   hold in this part's own data [O]:** two pairs that had no grade in the one-sequence pass got grade 0 when they
   were asked again alone with the same options (section 10.2). One sequence at a time, too, J3's answer to a pair
   can differ between two askings; what it depends on is not measured **[N]**. **From here on "J3" is the one-sequence protocol.** For the pairs of the first pool its grades are those
   of the pass called J3s in sections 5 to 7; the tables of those sections keep J3's batched first pass, as
   declared for them.
3. **A pair whose answer has no grade**: unit B3's plan, 12.7, for every judge: asked again at most twice with the
   same prompt, options and sampling; if it still has none, every figure is computed under each of the four
   grades and one that differs is given with its range, and a condition counts as held only if it holds under
   every grade.
4. Nothing is written into unit B3's `student/runs/` or into J1's store: frozen copies of the two runs.

### 10.2 What was done

- **The merge.** `agent/em-b3` at `91df06973` was merged into `agent/em-j2`. Unit B3's callers of the forms this
  unit changed were brought to them: `student_regrade.py` (the model is loaded by the loading options of the
  judge's view, which the record holds; a pair is asked again at most the stated number of times over every
  call, so that a pair of both runs' pools is not asked four times; that count is read from the store without a
  lock, so `again` is run one at a time for a store: two at once could each take the same budget, and the final
  test's launcher runs them in sequence); `student-env/stage2_jobs.py`, the
  repository's copy of the launcher, and its live copy in the unit's private directory (`student_judge.py view
  --from`); the benchmark's launcher `env/full-run.sh` in the data directory (`judge.py --options`). Each changed
  host file has its earlier text beside it (`….before-unit-J2`).
- **The frozen runs.** `student/judges/frozen-runs/tuning-37arms` and `tuning-reserved-37arms`: the 152 ranking
  and pool files of each of unit B3's two runs with their SHA-256, frozen 22:48 UTC; the files of each frozen run
  and of its live run had the same digests then **[O]**. 37 arms a slice. Pools: 25,390 pairs (whole-corpus run:
  R 3,680, T 14,164, H 7,546) and 24,727 (reserved run: R 3,565, T 13,616, H 7,546); 37,844 pairs in all, of
  which 18,903 are the first pool's.
- **J3's stores were put in their places** (section 5): the one-sequence pass is the judge's own store now.
- **The gradings [O]** (the records of each view's `judge/runs.jsonl`):

  | | J2, whole-corpus run | J2, reserved run | J3, whole-corpus run | J3, reserved run |
  |---|---:|---:|---:|---:|
  | Pairs the store held | 18,903 | 25,390 | 18,903 | 25,390 |
  | Pairs sent to the model | 6,487 | 12,454 | 6,487 (in 3 parts) | 12,454 (in 3 parts) |
  | Answers without a grade | 0 | 0 | 1 | 0 |
  | Load, seconds | 176 | 190 | 250 to 252 an instance | 221 to 222 |
  | Grading, seconds | 479 | 906 | 505 to 511 an instance | 928 to 933 |
  | Pairs a second | 13.5 | 13.7 | 12.7 (three times 4.2) | 13.4 (three times 4.5) |

  Each store then holds an answer for each of the 37,844 pooled pairs. (J1 lacked 12,397 of the reserved run where
  J2 and J3 lacked 12,454: J1's store also holds the smoke run's pairs.)

- **J3 in three instances.** Before the pairs were split, two instances of J3 on two pairs of GPUs graded the
  same 203 pairs of the whole-corpus run's lacking pairs: 203 of 203 the same grade and 203 of 203 the same
  answer text **[O]** (`judge_parts.py same`). Then each run's lacking pairs were graded in three parts (every
  third pair of the list) by three instances on GPUs 1 and 2, 3 and 4, 5 and 6, and the parts were appended to
  the store in the list's order by one process (`judge_parts.py merge`, which refuses parts that are not every
  part of the list as it is, each whole, of one prompt, model and options).
- **Pairs without a grade.** J2: none. J3: three pooled pairs had an answer without a
  grade (two of the first pool's one-sequence pass, each answer one character long; one of the new pairs of the
  whole-corpus run). They were asked again as 12.7 says (`student_regrade.py again`, at most two further answers
  each): two got a grade at their first further answer, and one has none after two further answers (its last
  answer is 212 characters long and holds no "GRADE"); that pair is in both runs' pools. So for J3 every figure
  of the rule (the differences and their intervals, the conditions, the recipes' means and eligibility, the A2
  reading) is computed under each of the four grades that pair could have; the grades' distribution, the agreement
  of judges and the mean grades of section 10.3 are of the observed answers, that pair left out, and are no ranges.
  Of the rule's figures one that the grade moves is printed as
  [its least, its most] where the two differ at two decimals (the widest such range of a primary difference is
  0.03 points), and a condition counts as held only if it holds under every grade. The harness's own handling
  (the pair's query left out for every arm) is not used. How it is computed for any number of such pairs
  (`judges_student.py`, `envelope`): each touched query's values under each grade of its own pairs; a difference
  and both ends of both intervals do not fall when one query's difference rises (the resamples being the same),
  so the least and the most are at the queries' least and most, and a condition holds under every grade exactly
  when it holds under the grades that are worst for the arm (a unit test compares this with every combination,
  one by one). **[I]** That two of the three pairs got a grade when asked again alone, although J3 one at a time
  repeated every answer in the two-instance check, says that its answer still depends on something beside the
  pair (the engine's state when the pair is asked: not measured **[N]**).
- **One reading for every judge.** `judges_student.py read` makes unit B3's reading (`student_rule.py`'s
  functions: the measures with both intervals, the conditions, the A2 reading, the recipes' eligibility) on a
  judge's view of the two frozen runs. For J1 it gives unit B3's own figures exactly (every value of the models'
  figures in its `student.json`, and the recipes of the recorded choice) **[O]**. The part that handles pairs
  without a grade, run on J1's view, where every pair has one, gives the same 1,549 figures **[O]**
  (`judges_student.py check`).

### 10.3 The figures

Points of the 0 to 100 scale; a difference is to eg2-768 (the stock model at 768 dimensions) over the same
queries; the first interval resamples single queries (the benchmark's, which the unit's rule reads on the tuning
split), the second clusters of queries. `student` is the October student, the start of every trained checkpoint;
`eg2` the stock model at that width. P, C, G: the rule's primary, confirming and guard condition. The full
tables (both runs, both widths, all eight models, the A2 reading of three models, the pairs by slice) are in
`j2-judges/tables/student-by-judge.md` and `student-agreement-*.md`.

- J1: `Qwen__Qwen3-30B-A3B-Instruct-2507-291488752f5d`; pooled pairs 37844, without a grade 0
- J2: `Qwen__Qwen3.8-27B-d71ef06ceff2`; pooled pairs 37844, without a grade 0
- J3: `mistralai__Mistral-Small-4-119B-2603-0025f252900a`; pooled pairs 37844, without a grade 1 (1, 1 by run): a figure that such a pair's grade moves is given as [its least, its most] where the two differ as printed, and a condition holds only if it holds under every grade

**256 dimensions, whole corpus: difference to eg2-768 (95 % interval over single queries; clustered interval), and the rule's conditions by each judge's grades**

| Model | J1: R+T nDCG@10 | J1: H nDCG@10 | J1: P, C, G | J2: R+T nDCG@10 | J2: H nDCG@10 | J2: P, C, G | J3: R+T nDCG@10 | J3: H nDCG@10 | J3: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.55 (+5.38 to +11.84; clustered +5.80 to +11.80) | +16.68 (+12.10 to +21.36) | P yes C yes G yes | +8.47 (+5.21 to +11.86; clustered +4.94 to +12.67) | +22.27 (+15.40 to +29.17) | P yes C yes G yes | [+5.07, +5.08] ([+2.57, +2.59] to [+7.61, +7.62]; clustered [+2.32, +2.33] to +7.59) | +20.80 (+16.10 to +25.65) | P yes C yes G yes |
| K-s2 | +8.58 (+5.40 to +11.88; clustered +5.58 to +12.17) | +17.99 (+13.27 to +22.85) | P yes C yes G yes | +8.42 (+5.10 to +11.88; clustered +4.67 to +12.84) | +22.45 (+15.44 to +29.48) | P yes C yes G yes | +5.36 ([+2.90, +2.92] to +7.89; clustered [+2.53, +2.54] to [+8.00, +8.01]) | +21.32 (+16.46 to +26.29) | P yes C yes G yes |
| LK-s1 | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) | +17.68 (+12.61 to +22.89) | P yes C yes G yes | +10.80 (+7.15 to +14.53; clustered +6.22 to +16.19) | +18.43 (+10.83 to +25.89) | P yes C yes G yes | +6.86 ([+4.30, +4.31] to [+9.41, +9.42]; clustered [+4.28, +4.29] to [+9.60, +9.61]) | +24.38 (+19.69 to +29.13) | P yes C yes G yes |
| LK-s2 | +10.58 (+7.17 to +14.07; clustered +6.80 to +15.33) | +18.44 (+13.70 to +23.31) | P yes C yes G yes | +11.15 (+7.51 to +14.90; clustered +6.39 to +16.66) | +18.56 (+10.86 to +26.11) | P yes C yes G yes | [+6.59, +6.60] ([+3.98, +3.99] to [+9.18, +9.20]; clustered [+3.95, +3.96] to [+9.50, +9.51]) | +23.43 (+18.77 to +28.14) | P yes C yes G yes |
| LK128-s1 | +10.11 (+6.83 to +13.48; clustered +6.38 to +14.59) | +17.75 (+12.72 to +22.90) | P yes C yes G yes | +11.16 (+7.57 to +14.89; clustered +6.56 to +16.50) | +17.80 (+10.35 to +25.30) | P yes C yes G yes | +6.81 (+4.16 to +9.41; clustered +3.82 to [+10.01, +10.02]) | +23.36 (+18.88 to +27.96) | P yes C yes G yes |
| LK128-s2 | +9.73 (+6.36 to +13.18; clustered +5.77 to +14.56) | +18.12 (+13.38 to +23.01) | P yes C yes G yes | +10.58 (+6.99 to +14.29; clustered +5.91 to +15.93) | +17.51 (+10.06 to +24.89) | P yes C yes G yes | [+6.11, +6.12] ([+3.48, +3.49] to [+8.75, +8.76]; clustered [+3.23, +3.25] to [+9.19, +9.21]) | +22.89 (+18.36 to +27.53) | P yes C yes G yes |
| student | +2.13 (-0.56 to +4.91; clustered -0.06 to +4.80) | +13.93 (+9.25 to +18.86) | P yes C no G yes | +0.85 (-2.12 to +3.83; clustered -2.67 to +4.90) | +11.78 (+5.41 to +18.14) | P no C no G yes | [+1.35, +1.37] ([-0.77, -0.75] to [+3.48, +3.50]; clustered [-0.57, -0.55] to [+3.25, +3.28]) | +17.66 (+13.46 to +21.84) | P yes C no G yes |
| eg2 | -3.10 (-5.00 to -1.28; clustered -4.91 to -1.02) | -2.89 (-6.02 to +0.15) | P no C no G yes | -3.93 (-5.72 to -2.18; clustered -6.15 to -1.37) | -3.61 (-9.05 to +1.75) | P no C no G yes | [-1.64, -1.63] ([-3.16, -3.15] to [-0.12, -0.11]; clustered [-3.05, -3.04] to [-0.07, -0.05]) | -1.41 (-4.37 to +1.51) | P no C no G yes |

Queries with a value (scored queries without one): J1 R+T 216 (0), H 143 (27); J2 R+T 211 (5), H 100 (70); J3 R+T 216 (0), H 132 (38).

**256 dimensions, reserved run: difference to eg2-768 (95 % interval over single queries; clustered interval), and the rule's conditions by each judge's grades**

| Model | J1: R+T nDCG@10 | J1: H nDCG@10 | J1: P, C, G | J2: R+T nDCG@10 | J2: H nDCG@10 | J2: P, C, G | J3: R+T nDCG@10 | J3: H nDCG@10 | J3: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.03 (+5.14 to +11.06; clustered +4.94 to +11.37) | +16.68 (+12.10 to +21.36) | P yes C yes G yes | +8.24 (+4.91 to +11.54; clustered +4.65 to +12.28) | +22.27 (+15.40 to +29.17) | P yes C yes G yes | [+6.52, +6.53] ([+3.93, +3.94] to [+9.13, +9.14]; clustered +3.38 to [+9.41, +9.42]) | +20.80 (+16.10 to +25.65) | P yes C yes G yes |
| K-s2 | +7.62 (+4.66 to +10.72; clustered +4.53 to +11.17) | +17.99 (+13.27 to +22.85) | P yes C yes G yes | +7.86 (+4.47 to +11.26; clustered +4.39 to +11.72) | +22.45 (+15.44 to +29.48) | P yes C yes G yes | [+6.23, +6.24] (+3.69 to +8.84; clustered [+3.08, +3.09] to [+9.29, +9.30]) | +21.32 (+16.46 to +26.29) | P yes C yes G yes |
| LK-s1 | +10.66 (+7.41 to +14.03; clustered +6.76 to +15.36) | +17.68 (+12.61 to +22.89) | P yes C yes G yes | +10.55 (+6.58 to +14.47; clustered +5.70 to +16.26) | +18.43 (+10.83 to +25.89) | P yes C yes G yes | +6.13 (+3.30 to +8.98; clustered +2.27 to [+9.66, +9.67]) | +24.38 (+19.69 to +29.13) | P yes C yes G yes |
| LK-s2 | +9.72 (+6.37 to +13.17; clustered +5.62 to +14.41) | +18.44 (+13.70 to +23.31) | P yes C yes G yes | +10.53 (+6.69 to +14.30; clustered +5.75 to +16.16) | +18.56 (+10.86 to +26.11) | P yes C yes G yes | +6.10 ([+3.30, +3.31] to +8.92; clustered [+2.36, +2.37] to +9.75) | +23.43 (+18.77 to +28.14) | P yes C yes G yes |
| LK128-s1 | +9.63 (+6.40 to +12.94; clustered +5.73 to +14.17) | +17.75 (+12.72 to +22.90) | P yes C yes G yes | +9.79 (+5.98 to +13.49; clustered +5.17 to +15.21) | +17.80 (+10.35 to +25.30) | P yes C yes G yes | [+5.66, +5.67] ([+2.85, +2.86] to [+8.53, +8.54]; clustered [+1.66, +1.68] to +9.28) | +23.36 (+18.88 to +27.96) | P yes C yes G yes |
| LK128-s2 | +9.03 (+5.71 to +12.49; clustered +4.76 to +13.81) | +18.12 (+13.38 to +23.01) | P yes C yes G yes | +9.82 (+6.04 to +13.51; clustered +4.83 to +15.57) | +17.51 (+10.06 to +24.89) | P yes C yes G yes | +5.31 ([+2.57, +2.58] to +8.11; clustered +1.64 to [+8.78, +8.79]) | +22.89 (+18.36 to +27.53) | P yes C yes G yes |
| student | +1.71 (-1.07 to +4.51; clustered -1.29 to +4.68) | +13.93 (+9.25 to +18.86) | P yes C yes G yes | +1.04 (-2.10 to +4.14; clustered -2.29 to +5.27) | +11.78 (+5.41 to +18.14) | P no C yes G yes | [+1.98, +1.99] ([-0.35, -0.33] to [+4.29, +4.31]; clustered [-0.72, -0.70] to [+4.58, +4.60]) | +17.66 (+13.46 to +21.84) | P yes C yes G yes |
| eg2 | -3.04 (-5.12 to -0.94; clustered -5.24 to -0.38) | -2.89 (-6.02 to +0.15) | P no C no G yes | -4.25 (-6.40 to -2.17; clustered -6.26 to -1.64) | -3.61 (-9.05 to +1.75) | P no C no G yes | [-3.34, -3.32] ([-5.13, -5.11] to [-1.54, -1.53]; clustered [-5.17, -5.15] to [-1.29, -1.26]) | -1.41 (-4.37 to +1.51) | P no C no G yes |

Queries with a value (scored queries without one): J1 R+T 215 (0), H 143 (27); J2 R+T 206 (9), H 100 (70); J3 R+T 215 (0), H 132 (38).

**128 dimensions, whole corpus: difference to eg2-768 (95 % interval over single queries; clustered interval), and the rule's conditions by each judge's grades**

| Model | J1: R+T nDCG@10 | J1: H nDCG@10 | J1: P, C, G | J2: R+T nDCG@10 | J2: H nDCG@10 | J2: P, C, G | J3: R+T nDCG@10 | J3: H nDCG@10 | J3: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.42 (+5.23 to +11.81; clustered +5.20 to +12.45) | +19.55 (+14.45 to +24.66) | P yes C no G yes | +7.40 (+4.01 to +10.92; clustered +3.27 to +12.29) | +18.56 (+10.63 to +26.29) | P yes C no G yes | [+4.83, +4.85] ([+2.16, +2.18] to [+7.56, +7.59]; clustered [+2.01, +2.02] to [+7.70, +7.73]) | +23.34 (+18.53 to +28.29) | P yes C no G yes |
| K-s2 | +8.34 (+5.23 to +11.68; clustered +4.99 to +12.46) | +19.82 (+14.69 to +25.05) | P yes C no G yes | +7.03 (+3.62 to +10.57; clustered +2.80 to +11.98) | +18.26 (+10.78 to +25.31) | P yes C no G yes | [+5.20, +5.22] ([+2.59, +2.61] to [+7.87, +7.89]; clustered [+2.31, +2.33] to [+8.04, +8.07]) | +23.26 (+18.34 to +28.23) | P yes C no G yes |
| LK-s1 | +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) | +21.04 (+15.49 to +26.46) | P yes C yes G yes | +7.84 (+4.41 to +11.34; clustered +3.13 to +13.43) | +16.06 (+8.36 to +23.84) | P yes C yes G yes | [+6.10, +6.13] ([+3.39, +3.42] to [+8.88, +8.92]; clustered [+3.52, +3.54] to [+9.16, +9.20]) | +27.76 (+22.90 to +32.57) | P yes C yes G yes |
| LK-s2 | +10.60 (+7.20 to +14.11; clustered +6.44 to +15.73) | +23.70 (+17.97 to +29.38) | P yes C yes G yes | +7.36 (+3.78 to +10.94; clustered +2.53 to +12.80) | +15.85 (+8.24 to +23.61) | P yes C yes G yes | [+5.56, +5.59] ([+2.86, +2.88] to [+8.30, +8.34]; clustered [+3.09, +3.11] to [+8.43, +8.47]) | +28.81 (+24.40 to +33.36) | P yes C yes G yes |
| LK128-s1 | +10.45 (+7.19 to +13.87; clustered +6.55 to +15.41) | +21.44 (+16.06 to +26.71) | P yes C yes G yes | +8.15 (+4.67 to +11.67; clustered +3.43 to +13.68) | +17.88 (+10.16 to +25.65) | P yes C yes G yes | [+6.02, +6.05] ([+3.37, +3.39] to [+8.76, +8.77]; clustered [+3.55, +3.56] to [+8.98, +9.01]) | +28.18 (+23.64 to +32.81) | P yes C yes G yes |
| LK128-s2 | +10.28 (+6.92 to +13.77; clustered +6.36 to +15.23) | +23.58 (+17.86 to +29.27) | P yes C yes G yes | +8.05 (+4.51 to +11.63; clustered +3.23 to +13.41) | +18.59 (+11.11 to +26.18) | P yes C yes G yes | [+5.99, +6.02] ([+3.26, +3.28] to [+8.79, +8.82]; clustered [+3.41, +3.44] to [+8.97, +9.00]) | +28.64 (+24.30 to +33.05) | P yes C yes G yes |
| student | -0.36 (-3.19 to +2.50; clustered -3.23 to +2.91) | +17.58 (+12.19 to +23.03) | P no C no G yes | -2.66 (-5.75 to +0.46; clustered -6.36 to +1.28) | +9.82 (+3.32 to +16.24) | P no C no G yes | -1.12 ([-3.42, -3.41] to +1.23; clustered -3.31 to +1.07) | +20.35 (+15.86 to +24.82) | P no C no G yes |
| eg2 | -11.59 (-14.20 to -9.04; clustered -14.13 to -8.91) | -0.95 (-5.19 to +3.39) | P no C no G yes | -13.24 (-15.72 to -10.79; clustered -15.61 to -10.80) | -6.58 (-13.00 to -0.40) | P no C no G no | [-7.54, -7.52] ([-9.80, -9.79] to [-5.39, -5.36]; clustered [-9.42, -9.38] to [-5.72, -5.71]) | +0.16 (-3.66 to +4.02) | P no C no G yes |

Queries with a value (scored queries without one): J1 R+T 216 (0), H 143 (27); J2 R+T 211 (5), H 100 (70); J3 R+T 216 (0), H 132 (38).

**128 dimensions, reserved run: difference to eg2-768 (95 % interval over single queries; clustered interval), and the rule's conditions by each judge's grades**

| Model | J1: R+T nDCG@10 | J1: H nDCG@10 | J1: P, C, G | J2: R+T nDCG@10 | J2: H nDCG@10 | J2: P, C, G | J3: R+T nDCG@10 | J3: H nDCG@10 | J3: P, C, G |
|---|---|---|---|---|---|---|---|---|---|
| K-s1 | +8.23 (+5.07 to +11.50; clustered +4.80 to +12.10) | +19.55 (+14.45 to +24.66) | P yes C no G yes | +7.04 (+3.50 to +10.57; clustered +3.07 to +11.46) | +18.56 (+10.63 to +26.29) | P yes C no G yes | [+5.26, +5.28] ([+2.52, +2.53] to +8.10; clustered +2.41 to +8.33) | +23.34 (+18.53 to +28.29) | P yes C no G yes |
| K-s2 | +8.53 (+5.47 to +11.73; clustered +5.32 to +12.20) | +19.82 (+14.69 to +25.05) | P yes C no G yes | +7.08 (+3.69 to +10.56; clustered +2.98 to +11.46) | +18.26 (+10.78 to +25.31) | P yes C no G yes | [+5.47, +5.48] ([+2.71, +2.72] to [+8.27, +8.28]; clustered [+2.66, +2.67] to [+8.61, +8.64]) | +23.26 (+18.34 to +28.23) | P yes C no G yes |
| LK-s1 | +8.79 (+5.35 to +12.30; clustered +5.10 to +13.02) | +21.04 (+15.49 to +26.46) | P yes C yes G yes | +7.53 (+3.70 to +11.28; clustered +2.71 to +13.12) | +16.06 (+8.36 to +23.84) | P yes C yes G yes | [+5.14, +5.15] ([+2.32, +2.33] to +7.95; clustered +1.45 to +8.85) | +27.76 (+22.90 to +32.57) | P yes C yes G yes |
| LK-s2 | +9.11 (+5.72 to +12.65; clustered +5.49 to +13.20) | +23.70 (+17.97 to +29.38) | P yes C yes G yes | +7.55 (+3.75 to +11.27; clustered +2.64 to +13.33) | +15.85 (+8.24 to +23.61) | P yes C yes G yes | +5.20 (+2.36 to [+8.05, +8.06]; clustered +1.57 to [+8.90, +8.91]) | +28.81 (+24.40 to +33.36) | P yes C yes G yes |
| LK128-s1 | +9.37 (+5.99 to +12.88; clustered +5.81 to +13.34) | +21.44 (+16.06 to +26.71) | P yes C yes G yes | +7.57 (+3.83 to +11.34; clustered +2.81 to +13.10) | +17.88 (+10.16 to +25.65) | P yes C yes G yes | +5.57 (+2.71 to +8.44; clustered +2.02 to +8.99) | +28.18 (+23.64 to +32.81) | P yes C yes G yes |
| LK128-s2 | +9.13 (+5.77 to +12.62; clustered +5.57 to +13.01) | +23.58 (+17.86 to +29.27) | P yes C yes G yes | +7.80 (+4.09 to +11.44; clustered +2.98 to +13.40) | +18.59 (+11.11 to +26.18) | P yes C yes G yes | +5.40 (+2.54 to +8.23; clustered +1.93 to [+8.89, +8.90]) | +28.64 (+24.30 to +33.05) | P yes C yes G yes |
| student | -1.46 (-4.46 to +1.52; clustered -4.53 to +1.72) | +17.58 (+12.19 to +23.03) | P no C no G yes | -3.31 (-6.64 to -0.10; clustered -6.94 to +0.30) | +9.82 (+3.32 to +16.24) | P no C no G yes | [+0.08, +0.09] ([-2.55, -2.54] to [+2.68, +2.69]; clustered [-2.95, -2.93] to [+3.14, +3.15]) | +20.35 (+15.86 to +24.82) | P no C no G yes |
| eg2 | -11.46 (-14.03 to -8.97; clustered -14.14 to -8.66) | -0.95 (-5.19 to +3.39) | P no C no G yes | -14.58 (-17.58 to -11.65; clustered -17.79 to -11.15) | -6.58 (-13.00 to -0.40) | P no C no G no | [-8.28, -8.26] ([-10.62, -10.59] to [-5.98, -5.97]; clustered [-10.84, -10.81] to [-6.10, -6.09]) | +0.16 (-3.66 to +4.02) | P no C no G yes |

Queries with a value (scored queries without one): J1 R+T 215 (0), H 143 (27); J2 R+T 206 (9), H 100 (70); J3 R+T 215 (0), H 132 (38).

**The confirming measure, S recall@10 of the target: difference to eg2-768 (95 % interval; clustered interval); it uses no grade and is the same for every judge**

| Model | 256, whole corpus | 256, reserved run | 128, whole corpus | 128, reserved run |
|---|---|---|---|---|
| K-s1 | +3.04 (+0.82 to +5.33; clustered +0.72 to +5.35) | +4.78 (+1.44 to +8.37; clustered +1.50 to +8.27) | -1.89 (-4.18 to +0.41; clustered -4.39 to +0.49) | +1.44 (-2.39 to +5.26; clustered -2.39 to +5.15) |
| K-s2 | +3.04 (+0.82 to +5.25; clustered +0.78 to +5.31) | +4.31 (+0.72 to +7.89; clustered +0.85 to +7.80) | -1.64 (-3.94 to +0.66; clustered -4.13 to +0.69) | +0.72 (-3.11 to +4.55; clustered -3.17 to +4.49) |
| LK-s1 | +12.14 (+9.84 to +14.44; clustered +9.84 to +14.62) | +11.00 (+7.42 to +14.59; clustered +7.58 to +14.60) | +7.88 (+5.50 to +10.25; clustered +5.48 to +10.40) | +6.22 (+2.87 to +9.57; clustered +2.92 to +9.69) |
| LK-s2 | +12.22 (+9.84 to +14.52; clustered +9.84 to +14.74) | +11.48 (+7.89 to +15.07; clustered +7.89 to +15.20) | +8.61 (+6.23 to +10.99; clustered +6.22 to +11.08) | +7.66 (+4.31 to +11.00; clustered +4.31 to +11.17) |
| LK128-s1 | +11.81 (+9.52 to +14.11; clustered +9.49 to +14.31) | +10.53 (+6.94 to +14.11; clustered +7.11 to +14.16) | +7.88 (+5.41 to +10.34; clustered +5.39 to +10.48) | +6.94 (+3.59 to +10.29; clustered +3.66 to +10.33) |
| LK128-s2 | +12.06 (+9.68 to +14.44; clustered +9.70 to +14.52) | +11.72 (+8.13 to +15.31; clustered +8.12 to +15.50) | +8.37 (+5.99 to +10.75; clustered +5.99 to +10.82) | +7.42 (+4.07 to +10.77; clustered +4.10 to +10.83) |
| student | -0.66 (-2.95 to +1.56; clustered -2.99 to +1.65) | +2.15 (-1.20 to +5.50; clustered -1.45 to +5.62) | -8.20 (-10.66 to -5.82; clustered -10.85 to -5.65) | -4.55 (-8.61 to -0.48; clustered -8.59 to -0.67) |
| eg2 | -4.02 (-5.66 to -2.38; clustered -5.86 to -2.25) | -4.55 (-7.18 to -1.91; clustered -7.43 to -1.78) | -18.70 (-21.25 to -16.24; clustered -21.69 to -15.91) | -15.31 (-19.38 to -11.24; clustered -19.47 to -11.36) |

**The recipes by each judge's grades: eligibility by the unit's rule and the mean primary difference at 256 (whole corpus; reserved run)**

| Recipe | J1: eligible | J1: mean at 256 | J1: on the reserved run | J2: eligible | J2: mean at 256 | J2: on the reserved run | J3: eligible | J3: mean at 256 | J3: on the reserved run |
|---|---|---:|---:|---|---:|---:|---|---:|---:|
| K | yes | +8.57 | +7.83 | yes | +8.45 | +8.05 | yes | [+5.21, +5.22] | +6.38 |
| LK | yes | +10.76 | +10.19 | yes | +10.98 | +10.54 | yes | [+6.72, +6.73] | [+6.11, +6.12] |
| LK128 | yes | +9.92 | +9.33 | yes | +10.87 | +9.80 | yes | +6.46 | [+5.48, +5.49] |

The recipe with the largest mean among the eligible ones, by each judge's grades: J1 "LK"; J2 "LK"; J3 "LK". The unit's recorded choice is the first judge's and stays.

**R+T nDCG@10 on the whole corpus without the 14 scored queries whose text a training passage holds (A2), by judge: difference to eg2-768**

| Model, width | J1: all scored queries | J1: without them | J1: those alone | J2: all scored queries | J2: without them | J2: those alone | J3: all scored queries | J3: without them | J3: those alone |
|---|---|---|---|---|---|---|---|---|---|
| LK-s1, 256 | +10.95 (+7.63 to +14.38; clustered +7.24 to +15.43) | +9.33 (+6.13 to +12.65; clustered +5.99 to +13.56) | +34.22 (+16.87 to +51.37; clustered +14.26 to +53.14) | +10.80 (+7.15 to +14.53; clustered +6.22 to +16.19) | +8.85 (+5.30 to +12.51; clustered +4.49 to +14.16) | +38.36 (+22.47 to +53.90; clustered +21.08 to +55.31) | +6.86 ([+4.30, +4.31] to [+9.41, +9.42]; clustered [+4.28, +4.29] to [+9.60, +9.61]) | [+5.84, +5.85] (+3.26 to [+8.38, +8.39]; clustered [+3.59, +3.60] to [+8.46, +8.47]) | +21.51 (+8.70 to +35.94; clustered +9.39 to +35.32) |
| LK-s1, 128 | +10.41 (+7.10 to +13.94; clustered +6.33 to +15.60) | +8.45 (+5.15 to +11.81; clustered +4.75 to +13.13) | +38.67 (+22.04 to +56.12; clustered +20.30 to +55.82) | +7.84 (+4.41 to +11.34; clustered +3.13 to +13.43) | +5.74 (+2.42 to +9.08; clustered +1.24 to +11.02) | +37.40 (+20.51 to +54.48; clustered +19.68 to +53.84) | [+6.10, +6.13] ([+3.39, +3.42] to [+8.88, +8.92]; clustered [+3.52, +3.54] to [+9.16, +9.20]) | [+5.20, +5.23] ([+2.45, +2.47] to [+7.98, +8.01]; clustered [+2.74, +2.75] to [+8.35, +8.40]) | +19.09 (+7.32 to +32.30; clustered +9.55 to +31.33) |
| student, 256 | +2.13 (-0.56 to +4.91; clustered -0.06 to +4.80) | +0.80 (-1.95 to +3.59; clustered -1.37 to +3.53) | +21.26 (+12.27 to +31.01; clustered +11.38 to +35.12) | +0.85 (-2.12 to +3.83; clustered -2.67 to +4.90) | -0.72 (-3.71 to +2.20; clustered -4.48 to +3.59) | +22.98 (+11.65 to +34.75; clustered +11.88 to +36.30) | [+1.35, +1.37] ([-0.77, -0.75] to [+3.48, +3.50]; clustered [-0.57, -0.55] to [+3.25, +3.28]) | [+0.84, +0.86] ([-1.41, -1.39] to [+3.03, +3.04]; clustered [-0.98, -0.97] to [+2.87, +2.89]) | +8.71 (+1.60 to +16.38; clustered +1.19 to +18.71) |
| student, 128 | -0.36 (-3.19 to +2.50; clustered -3.23 to +2.91) | -1.81 (-4.69 to +1.09; clustered -4.51 to +1.51) | +20.56 (+11.20 to +30.04; clustered +11.03 to +33.70) | -2.66 (-5.75 to +0.46; clustered -6.36 to +1.28) | -4.30 (-7.42 to -1.17; clustered -8.15 to -0.08) | +20.30 (+8.77 to +32.35; clustered +9.17 to +34.58) | -1.12 ([-3.42, -3.41] to +1.23; clustered -3.31 to +1.07) | -1.80 (-4.21 to +0.58; clustered -3.75 to +0.41) | +8.72 (+0.11 to +18.24; clustered -0.64 to +20.66) |
| eg2, 256 | -3.10 (-5.00 to -1.28; clustered -4.91 to -1.02) | -3.37 (-5.34 to -1.39; clustered -5.24 to -1.23) | +0.81 (-4.41 to +5.80; clustered -4.24 to +5.63) | -3.93 (-5.72 to -2.18; clustered -6.15 to -1.37) | -4.23 (-6.10 to -2.43; clustered -6.56 to -1.48) | +0.21 (-4.72 to +5.08; clustered -4.41 to +5.66) | [-1.64, -1.63] ([-3.16, -3.15] to [-0.12, -0.11]; clustered [-3.05, -3.04] to [-0.07, -0.05]) | [-1.61, -1.60] (-3.25 to [+0.05, +0.07]; clustered [-3.14, -3.13] to [+0.21, +0.22]) | -2.03 (-5.10 to +1.06; clustered -5.02 to +1.65) |
| eg2, 128 | -11.59 (-14.20 to -9.04; clustered -14.13 to -8.91) | -12.10 (-14.79 to -9.36; clustered -14.49 to -9.31) | -4.18 (-14.95 to +4.91; clustered -14.39 to +3.88) | -13.24 (-15.72 to -10.79; clustered -15.61 to -10.80) | -13.90 (-16.52 to -11.29; clustered -16.31 to -11.48) | -3.96 (-9.66 to +0.59; clustered -8.34 to +0.19) | [-7.54, -7.52] ([-9.80, -9.79] to [-5.39, -5.36]; clustered [-9.42, -9.38] to [-5.72, -5.71]) | [-7.84, -7.82] ([-10.19, -10.16] to [-5.51, -5.49]; clustered [-9.76, -9.73] to [-6.00, -5.98]) | -3.20 (-10.38 to +2.54; clustered -11.43 to +3.39) |

Queries with a value, without them and those alone: J1 202 and 14; J2 197 and 14; J3 202 and 14.

Over the whole-corpus run's pool:

**Each judge's grades of the pool**

| Judge | Pairs | Without a grade | Grade 0 | Grade 1 | Grade 2 | Grade 3 | Mean grade | Grade 2 or higher |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| J1 | 25390 | 0 | 12373 | 6452 | 1248 | 5317 | 0.981 | 0.259 |
| J2 | 25390 | 0 | 16798 | 4925 | 1137 | 2530 | 0.582 | 0.144 |
| J3 | 25390 | 1 | 13946 | 8050 | 2788 | 605 | 0.608 | 0.134 |

**Agreement of each pair of judges, over the pairs both graded**

| Judges | Pairs of | Pairs | Same grade | Same side of grade 2 | Kappa, linear weights | Kappa, quadratic weights |
|---|---|---:|---:|---:|---:|---:|
| J1, J2 | all | 25390 | 0.636 | 0.827 | 0.500 | 0.587 |
| J1, J2 | R+T | 17844 | 0.531 | 0.764 | 0.435 | 0.525 |
| J1, J2 | H | 7546 | 0.885 | 0.974 | 0.303 | 0.337 |
| J1, J3 | all | 25389 | 0.589 | 0.815 | 0.453 | 0.545 |
| J1, J3 | R+T | 17843 | 0.469 | 0.748 | 0.361 | 0.456 |
| J1, J3 | H | 7546 | 0.873 | 0.973 | 0.407 | 0.474 |
| J2, J3 | all | 25389 | 0.625 | 0.854 | 0.434 | 0.535 |
| J2, J3 | R+T | 17843 | 0.507 | 0.798 | 0.357 | 0.460 |
| J2, J3 | H | 7546 | 0.904 | 0.988 | 0.279 | 0.329 |

**Pairs that only the arms of one group of models hold, by that group; pairs of all: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 3728 | 3728 | 0.130 | 0.016 | 0.113 |
| reference | 1650 | 1650 | 1.326 | 0.898 | 0.790 |
| start | 2587 | 2587 | 1.096 | 0.566 | 0.676 |
| stock | 4815 | 4815 | 0.878 | 0.464 | 0.587 |
| trained | 6487 | 6486 | 1.356 | 0.792 | 0.818 |
| held by more than one | 6123 | 6123 | 1.041 | 0.721 | 0.626 |
| every pair | 25390 | 25389 | 0.981 | 0.582 | 0.608 |

**Pairs that only the arms of one group of models hold, by that group; pairs of R+T: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 2159 | 2159 | 0.215 | 0.025 | 0.189 |
| reference | 1261 | 1261 | 1.691 | 1.162 | 1.008 |
| start | 2151 | 2151 | 1.287 | 0.676 | 0.789 |
| stock | 3712 | 3712 | 1.126 | 0.599 | 0.755 |
| trained | 5453 | 5452 | 1.577 | 0.934 | 0.950 |
| held by more than one | 3108 | 3108 | 1.755 | 1.328 | 1.062 |
| every pair | 17844 | 17843 | 1.322 | 0.808 | 0.821 |

**Pairs that only the arms of one group of models hold, by that group; pairs of H: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 1569 | 1569 | 0.013 | 0.004 | 0.010 |
| reference | 389 | 389 | 0.144 | 0.044 | 0.082 |
| start | 436 | 436 | 0.154 | 0.021 | 0.119 |
| stock | 1103 | 1103 | 0.043 | 0.008 | 0.021 |
| trained | 1034 | 1034 | 0.190 | 0.043 | 0.121 |
| held by more than one | 3015 | 3015 | 0.304 | 0.096 | 0.177 |
| every pair | 7546 | 7546 | 0.173 | 0.050 | 0.104 |

Over the reserved run's pool:

**Each judge's grades of the pool**

| Judge | Pairs | Without a grade | Grade 0 | Grade 1 | Grade 2 | Grade 3 | Mean grade | Grade 2 or higher |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| J1 | 24727 | 0 | 13259 | 6128 | 1075 | 4265 | 0.852 | 0.216 |
| J2 | 24727 | 0 | 18083 | 4090 | 846 | 1708 | 0.441 | 0.103 |
| J3 | 24727 | 1 | 14823 | 7400 | 2161 | 342 | 0.516 | 0.101 |

**Agreement of each pair of judges, over the pairs both graded**

| Judges | Pairs of | Pairs | Same grade | Same side of grade 2 | Kappa, linear weights | Kappa, quadratic weights |
|---|---|---:|---:|---:|---:|---:|
| J1, J2 | all | 24727 | 0.647 | 0.843 | 0.454 | 0.538 |
| J1, J2 | R+T | 17181 | 0.542 | 0.786 | 0.404 | 0.490 |
| J1, J2 | H | 7546 | 0.885 | 0.974 | 0.303 | 0.337 |
| J1, J3 | all | 24726 | 0.614 | 0.834 | 0.430 | 0.511 |
| J1, J3 | R+T | 17180 | 0.501 | 0.772 | 0.352 | 0.434 |
| J1, J3 | H | 7546 | 0.873 | 0.973 | 0.407 | 0.474 |
| J2, J3 | all | 24726 | 0.649 | 0.880 | 0.393 | 0.490 |
| J2, J3 | R+T | 17180 | 0.537 | 0.833 | 0.331 | 0.429 |
| J2, J3 | H | 7546 | 0.904 | 0.988 | 0.279 | 0.329 |

**Pairs that only the arms of one group of models hold, by that group; pairs of all: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 3719 | 3719 | 0.151 | 0.020 | 0.122 |
| reference | 1551 | 1551 | 1.146 | 0.654 | 0.671 |
| start | 2499 | 2499 | 0.916 | 0.400 | 0.585 |
| stock | 4599 | 4599 | 0.748 | 0.340 | 0.483 |
| trained | 6150 | 6149 | 1.150 | 0.595 | 0.679 |
| held by more than one | 6209 | 6209 | 0.956 | 0.579 | 0.547 |
| every pair | 24727 | 24726 | 0.852 | 0.441 | 0.516 |

**Pairs that only the arms of one group of models hold, by that group; pairs of R+T: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 2150 | 2150 | 0.252 | 0.032 | 0.203 |
| reference | 1162 | 1162 | 1.481 | 0.858 | 0.868 |
| start | 2063 | 2063 | 1.077 | 0.480 | 0.683 |
| stock | 3496 | 3496 | 0.971 | 0.445 | 0.629 |
| trained | 5116 | 5115 | 1.344 | 0.706 | 0.792 |
| held by more than one | 3194 | 3194 | 1.571 | 1.036 | 0.897 |
| every pair | 17181 | 17180 | 1.151 | 0.613 | 0.696 |

**Pairs that only the arms of one group of models hold, by that group; pairs of H: each judge's mean grade**

| Holder | Pairs | Graded by every judge | J1 mean grade | J2 mean grade | J3 mean grade |
|---|---:|---:|---:|---:|---:|
| random | 1569 | 1569 | 0.013 | 0.004 | 0.010 |
| reference | 389 | 389 | 0.144 | 0.044 | 0.082 |
| start | 436 | 436 | 0.154 | 0.021 | 0.119 |
| stock | 1103 | 1103 | 0.043 | 0.008 | 0.021 |
| trained | 1034 | 1034 | 0.190 | 0.043 | 0.121 |
| held by more than one | 3015 | 3015 | 0.304 | 0.096 | 0.177 |
| every pair | 7546 | 7546 | 0.173 | 0.050 | 0.104 |


### 10.4 What these columns show and what they cannot

**What the columns show [O].** (1) The chosen checkpoint's gain is there under each judge. LK, seed 1 at 256
dimensions is above the stock model at 768 on R+T by +10.95 (J1), +10.80 (J2) and +6.86 (J3) points on the whole
corpus, and by +10.66, +10.55 and +6.13 on the reserved run; every interval, over single queries and over clusters,
lies above zero (the lowest end is +2.27, J3's clustered interval on the reserved run). At 128: +10.41, +7.84 and
+6.10 to +6.13. The rule's three conditions hold for it at 256 and at 128 by each judge's grades, on both runs. (2) By
each judge's grades all three recipes are eligible and LK has the largest mean primary difference at 256 on the whole
corpus (J1 +10.76, J2 +10.98, J3 +6.72 to +6.73), ahead of LK128 (+9.92, +10.87, +6.46) and K (+8.57, +8.45, +5.21 to
+5.22): no judge's grades would have put another recipe first, and the trained arms that fail a condition are the same
under each judge (K at 128, on the confirming condition, which reads no grade). On the reserved run J3 has K above LK
(+6.38 against +6.11 to +6.12); the unit's rule reads the whole corpus. (3) The judge of the same family as the writer
of the training queries and the stronger judge of that family give the chosen checkpoint nearly the same gain at 256
(+10.95 and +10.80); the judge of the other family gives 0.63 of it. Other R+T differences are smaller under J3 by a like share:
the stock model's loss at 128 is 0.65 of J1's (−7.52 to −7.54 against −11.59), the October student's gain at 256 is
0.64 of J1's, and in the first pool J3's one-sequence pass gave the reference model 0.63 and the random control 0.77 of
J1's distance (section 6.1). On H the same checkpoint's gain is larger under J3 than under J1: +24.38 against +17.68
at 256, +27.76 against +21.04 at 128. So J3 does not shrink every difference, and the R+T figures do not say whether
its smaller gain is a narrower use of the scale or another judgment of what the student retrieves. (4)
Without the 14 scored queries whose text a training passage holds, the chosen checkpoint at 256 has +9.33 (J1), +8.85
(J2) and +5.84 to +5.85 (J3); each interval lies above zero. (5) The pairs that only the trained checkpoints' arms
found on R+T (5,453) have a mean grade above that of the whole R+T pool under each judge, by nearly the same factor:
1.19 (J1), 1.16 (J2), 1.16 (J3); against the pairs that only the stock model's arms found the factors are 1.40, 1.56
and 1.26. The judge of the other family grades what the student retrieves above what the stock model retrieves, by
less than the two Qwen judges do. (6) At 128 dimensions J2 takes 2.6 points from the chosen checkpoint's gain (+7.84
against J1's +10.41) and J3 gives it +6.1: the gain at 128 is less sure in size than at 256, and present under each.
(7) The judges agree with one another on these two pools about as on the first: the same grade for 0.59 to 0.65 of the
pairs, the same side of grade 2 for 0.82 to 0.88, kappa 0.39 to 0.50 (linear) and 0.49 to 0.59 (quadratic).

**What they cannot show.** One further judge is of the family of the model that wrote the training queries (J2: its
agreement with J1 on the student's gain is not evidence against a family effect). The one judge of another family orders the
fewest of the sanity set's twins as constructed (one sequence at a time 66 above and 5 below, against 75 and 3, 84 and
1: section 4; that set tests the pipeline, not the judging of the private task), it gives grade 3 to 605 of the 25,389
pairs it graded of the whole-corpus pool, and it was asked one sequence at a time because its batched answers are not
repeated exactly; its column is of that protocol and of the triton kernels,
with one pair under each grade it could have. No person graded a pair: three language models reading one prompt can
share an error, and where J3 gives two thirds of the Qwen judges' gain the tables do not say which size is right. The
figures are of the tuning split, on which the checkpoint was chosen: they are selection figures by three judges, not a
test; the final test is not run. The recorded choice is J1's and stays.

### 10.5 Times

| Started (UTC) | Run (log and status file in `j2-judges/logs/`) | GPUs | Seconds |
|---|---|---|---:|
| 22:48:40 | b-grade-tuning-37arms-J2 | 7 | 670 |
| 22:50:36 | b-check-a-J3 | 1 and 2 | 276 |
| 22:50:36 | b-check-b-J3 | 3 and 4 | 277 |
| 22:55:31 | b-part-1-tuning-37arms-J3 | 1 and 2 | 768 |
| 22:55:31 | b-part-2-tuning-37arms-J3 | 3 and 4 | 777 |
| 22:55:31 | b-part-3-tuning-37arms-J3 | 5 and 6 | 774 |
| 22:59:50 | b-grade-tuning-reserved-37arms-J2 | 7 | 1110 |
| 23:08:29 | b-part-1-tuning-reserved-37arms-J3 | 1 and 2 | 1162 |
| 23:08:29 | b-part-2-tuning-reserved-37arms-J3 | 3 and 4 | 1162 |
| 23:08:29 | b-part-3-tuning-reserved-37arms-J3 | 5 and 6 | 1167 |
| 23:27:57 | b-again-tuning-37arms-J3 | 1 and 2 | 234 |
| 23:31:52 | b-again-tuning-reserved-37arms-J3 | 1 and 2 | 4 |

12 runs on a GPU, 4.16 GPU hours (seconds times the number of GPUs); none failed. Without a GPU: `measure.py` on each view (two runs side by side, 7 to 9 minutes), the readings (1.5 to 3 minutes a judge), the tables. Both parts of this unit together: 9.32 GPU hours. **[O]** the status files.
