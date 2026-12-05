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
  `model.safetensors.index.json`. For a model loaded from another weight format of its directory the options, not
  the identity, say which files were read.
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

**J3 does not repeat itself on this set when sequences share a batch, and does when they do not [O].** Of its 41
grades that differ between the two runs, 37 moved by one grade and 4 by two; 186 of 200 are on the same side of
grade 2. With `max_concurrent_sequences` 1 (a scratch copy of its options, `j2-judges/env/mistral-one-sequence.json`;
4.6 and 4.8 pairs a second) two runs gave the same 200 grades and the same 200 answer texts: related 1.47, unrelated 0.39,
related above its twin 66, equal 29, below 5; against the two batched runs these grades are the same for 151 and
149 of 200. So what shares a batch with a pair moves J3's answer, far more than it moves J1's or J2's. **Not known
[N]:** whether that is the model (128 experts chosen per token), its 8-bit weights or the triton kernels: no run
separates them. J3 is also weaker than J1 and J2 at the set's own task: it grades 12 related pairs below their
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
**[O]**. A view is made of a frozen run, and a frozen run is graded, only while its files are those of its list. A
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
that no pair shares a batch with another. Both are kept apart from J3's store (in `student/judges/second-pass/` and
`student/judges/one-sequence/`, private). J3's grade is its first pass, as fixed before any pass was read.

`measure.py` then ran unchanged on each view. For J1 the frozen run measures to the benchmark's `metrics.json`
exactly, the run's name apart **[O]**.

## 6. Results

All figures are points of a 0 to 100 scale, as in the benchmark's results; a difference is to eg2-768 over the same
queries with the 95 % interval of the paired bootstrap (10,000 resamples, seed 20261205). Slice S has no grades: its
column is the same under every judge and is given once, with J1. The number of queries differs between judges
because a query whose pool has nothing above grade 0 under a judge has no nDCG under that judge. J3b and J3s are
J3's second pass and its pass with one sequence at a time (section 5).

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
family question. J3 (`Mistral-Small-4-119B-2603`) is of another family and is the weaker judge by every check this
unit has: on the sanity set 67 related pairs above their twins and 12 below, and grades that move with what shares a
batch (159 of 200 the same in two runs). On the pool its two batched passes agree on 97.7 % of the pairs (kappa 0.97)
and move an arm's primary difference by at most 0.60 points; but its pass with one sequence at a time agrees with
either of them on 83.7 % only (kappa 0.76 linear, 0.82 quadratic) and moves a student arm's primary difference by up
to 1.7 points and a guard difference by up to 3.5 (section 6.1: J3, J3b, J3s). **[I]** The two batched passes agree
because the same pairs in the same order form nearly the same batches, not because J3's grade is a property of the
pair. **Measured: J3's grade of a pair depends on what shares a batch with it; whether through the model, its 8-bit
weights or the triton kernels is not known [N].** It gives grade 3 to 403 of 18,903 pairs: its scale is in practice 0
to 2. It can be trusted for the direction and the rough size of a large difference as another family sees it, not for
a difference of one or two points. None of the judges was checked against a person's grades **[N]**.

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
   −0.33 to +4.56) and more on H (+19.29 at 768): the size of the gain under J3 is known to about a point and a half,
   its sign at 768 under every column. The pairs that only the student's arms found on R+T have a higher mean grade
   than those that only the stock model's arms found, under each judge: by 0.22 (J1), 0.17 (J2) and 0.09 (J3) of a
   grade.
4. **The reference model's lead is smaller under the judge of the other family, and so is every large difference.**
   reference-full is +14.60, +17.00 and +10.13 above the stock model on R+T (+9.92 and +9.24 under J3b and J3s). J3's
   figure is 0.69 of J1's; J3's loss of eg2-128 is 0.73 of J1's and its distance of the random control 0.76 of J1's.
   **[I]** A judge whose scale is narrower shrinks large differences alike; the tables do not single out the Qwen
   embedding model as what J3 grades down. Beside it: the pairs that only the reference model found on R+T are graded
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
final test is fixed beforehand. For J3 the facts are: batched, it grades 145 pairs a second and its grade of a pair
depends on the other pairs of its batch; one sequence at a time, it grades 4.4 pairs a second (18,903 pairs in 71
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
  --views J1=<view>,J2=<view>,…`.
- The launchers (the GPU guard on `nvidia-smi`, logs, status files) and every log are under
  `/mnt/jade-locust/pshirshov/ponygirls-embedding-models/j2-judges/` (`env/`, `logs/`, `sanity/`, `tables/`).
- What other users of the harness must change: `judge.py` takes `--options <file>`; `student_judge.py view` takes
  `--from <run directory>`; `local_llm.LocalModel` takes the options as its second argument (the three writers of
  queries, `write_queries.py`, `final_prepare.py` and `student_queries.py`, pass `local_llm.PLAIN_OPTIONS`). The
  launcher `env/full-run.sh` of the benchmark's data directory calls `judge.py` without `--options` and was not
  changed by this unit **[N]**.
