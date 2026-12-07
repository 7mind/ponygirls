# A student for 256 (and 128) dimensions: the training plan

Unit B3 of the campaign "embedding models", part A. Written on 2026-12-05 (UTC), **before any training result
exists**: no student was trained and no arm was scored. What was run for the plan is listed in section 11 (counts,
timings, and a toy of the trainer's chain whose weights were deleted). Aggregates only: no query, no piece, no id.

Marks: **[R]** read or run for this plan; **[D]** a definition this plan makes where the owner's words, the
benchmark's method and the trainer's code leave the case open (section 10 lists those for the coordinator); **[I]**
inferred, not observed. "N" is the neighbouring embedding repository at its commit `5cec312` (branch `main`, clean
on 2026-12-05); its files are cited relative to its root. "The harness" is `scripts/embedding-benchmark/`; "the
corpus" is the benchmark's sample (3,953 sessions with pieces, 1,858,117 pieces); "the start" is the October
stage-1 student, `/mnt/jade-locust/pshirshov/ptxtest/data/runs/m3/M3-F1-eg2-w2-anchorC-mse5-s1/model` (the
benchmark's arm `student`; SHA-256 of its weights `3506dd2f…281c65`). Private paths are relative to
`/mnt/jade-locust/pshirshov/ponygirls-embedding-benchmark/` unless they begin with `/`.

## 1. The plan in numbers

| | |
|---|---|
| Training sessions | 4,368 of the 8,430 sessions outside the sample pass every rule (4,125 producer ids, 205 families); 1,687,467 pieces |
| Passages, queries | about 1.48 million passages; about 560,000 drawn as sources (at most 200 a session), four prompts, about 470,000 queries kept |
| Teacher vectors | Qwen3-Embedding-8B, 4,096 dimensions, the benchmark's reference path, over about 1.95 million texts |
| Arms | K, LK, LK128, two seeds each; about 1,800 steps and 67 minutes a run on one GPU |
| Reserve | 87 families give no training session: 1,532 sessions of the corpus are of families none of whose sessions was trained on (corrected and amended: 12, A5) |
| Final test | 96 scored held-out queries and every query after 2026-12-05T01:00Z: about 190 two days later, ±3.0 points (amended: 12, ruling 5, A4, A11) |
| Budget | about 34 GPU-hours on GPUs 1 to 7, about 9 hours of wall time when the GPUs are free |

## 2. The trainer

Read **[R]**: N's `distill/train_fast.py`, `train.py`, `fast/{loss,batching,embed_rows}.py`, `build_fq_corpus.py`,
`tokcache.py`, `teacher_embed.py`, `corpus.py`, `export_bf16.py`, `env/queues/fq_pilot_*.json`, the six documents
the brief names, and the outputs of its October runs under `/mnt/jade-locust/pshirshov/ptxtest/data/`.

**The domain stage** is one epoch over 995,000 production queries of a web search with the passages it returned,
from the start, on one GPU. A step (`fast/batching.py:125–138`) has a retrieval block of 256 queries, one returned
passage each and 512 random passages, and three anchor blocks of 256, 128 and 128 public texts.

- **K** (`fast/loss.py:22–47`): per width d with weight w_d, KL(softmax(T/τ) ‖ softmax(S_d/τ)) row by row over all
  pairs of the retrieval block without the diagonal; T the teacher's cosines at its full 4,096 dimensions, S_d the
  student's over its first d coordinates, normalised; τ = 0.05 on both sides.
- **L** (`fast/loss.py:50–62`): per width, cross-entropy of the query's positive among the block's passages at
  τ = 0.05; the positive drawn among the first three returned passages with weight 1/log2(1 + rank); never a
  negative (`fast/batching.py:94–123`): the query's other returned passages; passages of the positive's text or URL.
- **Anchors**: public texts of the stage-1 corpus under the similarity, classification and clustering prompts,
  pulled to the start's own vectors with KL 1 + similarity-MSE 5 (`--block-teacher`; `train_fast.py:202–212`).
  Without them N's general screen lost more (retrieval −2.69 against −1.73 at 128).
- **Widths** 768, 512, 256, 128 weighted 1, 1, 1, 4 (stage 1: 1, 1, 1, 2). AdamW at 1e-5 (N's arms at 5e-6, 1e-5
  and 2e-5 lie within 0.24 points on its target), weight decay 0.01, 5 % warm-up, cosine to a tenth, gradient
  clipped at 1 (`train_fast.py:585–590, 618`); a block's loss is divided by the number of blocks (`:241`).
- **N's result**, one seed, at 128: K +4.48, L +6.39, L with K +6.39 points over the start on its web benchmark;
  on its general screen (retrieval): K +0.73, L with K +0.57, L alone −1.73.

**Data, entry points, environment.** `build_fq_corpus.py build` makes `corpus.parquet` (rows Q, D, anchors; ids
are row numbers; `id, mode, text, pair, split, results, result_ranks, dup_group, origin_id`) from a table of
queries with returned passages (`query_id, query_text, results[rank, url, content]`); `tokcache.py build|verify`
the token ids of every row under the model's prompt, cut at `--max-len`; `build_fq_corpus.py teacher-merge` one
array `[rows, 4096]` of 2-byte floats in id order from shard files; `fast/embed_rows.py` the start's vectors of the
anchor rows; then `train_fast.py`, `export_bf16.py` (N's command lines: `env/queues/fq_pilot_kl.json`). October's
environment (a pod's `.venv`, `env/env.sh`) belongs to another user id here; the benchmark's `env/python.sh
quality` enters N's Python (3.14.8, torch 2.14.1, sentence-transformers 6.1.0, triton 3.8.0, mteb 2.26.7) through
an unprivileged user and mount namespace: **[R]** every step of the toy below ran so; nothing needs `sudo`.

**Throughput and sizes [R]** (`runs/fq_pilot/fq-{K,LK}-s1/`): 3,886 steps, 242,600 tokens and 1.05 s a step,
69.6 GB of the GPU's 80, 4,113 s on one H100. A run writes 4.7 GB: `model/` (4-byte floats, 1.1 GB), `model_bf16/`
(0.55 GB), `ckpt/state.pt` (3.1 GB), `args.json`, two logs, `agreement.json`. N's corpus of 7.18 million rows took
815 s to build, its token cache 248 s; its teacher array is 58.8 GB.

**What does not carry over.**

1. **L's data.** We have no log of queries with returned passages at scale: 82 and 244 search calls in all, and
   they are the benchmark. Pairs are written (3.4); the positive is the passage its query was written from
   (`--positive-k 1`); a group of equal passages becomes a family (3.3).
2. **The cut at 512 tokens.** Of 100,000 seeded pieces of the corpus under the document prompt **[R]**
   (`student/plan/token_lengths.py`): median 533 tokens, mean 482, 99 % at most 1,104, longest 2,057; 53.4 % exceed
   512, 1.64 % exceed 1,024 (the start's limit), 0.004 % exceed 2,048. The plan trains with `--max-len 2048` and
   leaves a longer passage out **[D]**: student and teacher then read the same text.
3. **The builder strips trailing white space** (`build_fq_corpus.py:236`). 22.5 % of the pieces of 100 exported
   sessions end in it **[R]**; over 1,331 of them the start's vectors of the stored and of the stripped text have
   a cosine of 0.9990 at the median and 0.942 at the first percentile (two computations of one text: 0.9996 at
   the least). Production embeds the stored text, and so does the plan: the one change to N (section 9).
4. **The teacher's path.** N's `teacher_embed.py` (vLLM's pooling runner, a web-search instruction, a cut at 1,100
   tokens) is replaced by the harness's `embed.py` (3.5).
5. **Multimodal placeholders.** The trainer refuses the token ids of the model's image, audio and video
   placeholders (`train_fast.py:73`) and the builder drops such texts: 168 of the corpus's pieces hold one **[R]**.
6. **The saved limit.** A run saves `tokenizer_config.json` with `model_max_length` equal to `--max-len` (the
   start: 1,024; the stock model: none) **[R]**. The harness applies no limit; a server may (10.6).
7. **Evaluation**: N's web benchmark is not used; its general screen is control 7.4.

**The toy of the whole chain [R]** (`student/plan/toy_run.sh`, GPU 7, N's code unchanged; 100 exported training
sessions, 390 written queries, 5,987 passages, 24,600 anchor rows). The builder takes a table whose `url` is the
family (32 families, 32 groups); N's check of the token cache finds no difference in 3,176 rows.

- **The trainer's inputs are the harness's**: the trainer takes the checkpoint's own `Retrieval-query` and
  `Retrieval-document` prompts, which are production's `task: search result | query: ` and `title: none | text: `;
  the start's `tokenizer.json` is the stock model's, byte for byte. For all 6,377 query and passage rows the cached
  ids equal those of the harness's tokenization (171 rows exceed 1,024 tokens); the trainer's encoder and
  `embed.py` give vectors of the start with a cosine of at least 0.99964 at 768 and 0.99967 at 256.
- 40 steps of LK with anchors at `--max-len 2048`: 2.24 to 2.28 s a step, 422,000 tokens a step, 69.4 GB.
- 3 steps at learning rate 0: all 413 saved tensors equal the start's bit for bit (after the 40 steps, 389
  differ). The trainer writes no model for zero steps (`train_fast.py:649`); this is the form of control 7.2.

## 3. The training data

All of it private, under `student/` (mode 0700; inside the benchmark's data directory, whose parent needs sudo).

### 3.1 Sessions, and what each rule removes

Read **[R]**: `chronicle session` for each of the 8,430 sessions of the benchmark's frame outside its sample (8,430
requests, 742 s, none failed; `student/plan/list_sessions.py`), joined by producer id to the benchmark's scan of the
transcripts; then the rules (`student/plan/training_list.py`), applied in this order:

| Rule, on stored fields | Removes | Leaves |
|---|---:|---:|
| (a) its producer id is a sampled session's (3,812 producer ids of the 4,000 sampled; this takes restored copies) | 647 | 7,783 |
| it has no transcript on this host and hence no time (12 Historian episodes): cannot be shown to precede the cut | 12 | 7,771 |
| (b) a benchmark query was asked under its producer id (74 ids, 25 of them sampled; of either split, of either service) | 49 | 7,722 |
| (c) its last timestamp is not before the cut, 2026-12-01T21:42:39.359Z, the time of the earliest held-out query | 1,551 | 6,171 |
| reserve **[D]** (3.2): its family is one of the 87 reserved families | 1,803 | 4,368 |

- Queries after 2026-12-05T01:00Z (section 6) are asked in sessions that end after the cut: (c). A restored copy
  of an asking session shares its producer id: (b). The times are the benchmark's scan's (01:19Z); part B scans
  again just before and after the export and removes a session whose last timestamp is not before the cut in either
  (amended: 12, A1).
- **One session a producer id [D]**: 185 of the 4,125 producer ids have several (restored copies); the one with
  the most pieces is read. `chronicle chunks --limit 1` for the 6,171 sessions that pass (a) to (c) **[R]** (12,328
  requests, 863 s): 1,816,410 pieces in the 4,368 (median 255, largest 50,772), 1,687,467 with one a producer id.
- **Pace [R]**: the benchmark's unchanged `export_chronicle.py` on a seeded hundred of them (`draw_sample`, seed
  20261206): 32,995 pieces, 487 requests, 48.7 s with 8 workers; for 4,125 sessions about 23,000 requests and 40
  minutes. The plan takes **all** of them, not a subset: the pairs come from a capped draw (3.4).

### 3.2 What the rules do not exclude, and the reserve of families

- **Families.** 6,012 of the 6,171 sessions that pass (a) to (c) are of a family (a root conversation and its
  sub-agents) that also has a session of the corpus (192 of their 270 families); only 254 of the corpus's 3,953
  sessions are of families none of whose sessions passes (a) to (c), 33 of them from before the cut.
- **Equal text.** 3,925 of the hundred sessions' 32,995 pieces (11.9 %) have exactly the text of a piece of the
  corpus (2,290 of the own family only, 969 of the own and others, 666 of others only) **[R]**
  (`student/plan/text_overlap*.py`); the corpus itself holds 1,598,497 distinct texts. **Rule (e) [D], added by
  this plan**: a passage whose text, trailing white space apart, equals a piece of the corpus is not trained on.
- **Near-equal text** (the same content cut at other offsets; the same files read in many families) is not
  excluded. Part B reports, for 20,000 seeded training passages, the share of their lines of 40 bytes or more that
  occur in pieces of the corpus.
- **The asking families.** (b) removes the session that asked, not its sub-agents (4,260 of the 7,478 producer
  ids outside the sample are of the 74 asking families). The final test needs no rule for them: every training
  text predates its earliest query (amended: 12, A2). For the selection it is a weakness: a sub-agent can hold
  what a search returned.

**The reserve [D].** The brief asks for results "separately for queries whose graded sessions are of families with
and without training sessions, if the counts allow". **Without a reserve they do not** (254 sessions, 6 %). So a
third of the families gives no training session: the corpus's 260 families are ordered by their number of corpus
sessions, descending (ties by id), and those at positions 1, 4, 7, … (from 0) are reserved: 87 families, 65 of
which would have given 1,803 sessions (`student/plan/holdout_counts.py`). (Amended: 12, A5: a family is a connected
component; why these positions; the reserved corpus's two kinds; what the reserved run is.)

- **The reserved corpus**: the 1,532 corpus sessions (645,883 pieces; 956 end before the cut) whose family has no
  training session; 2,415 are of families with one, 6 have no family.
- **A split by queries still fails**: of the 213 tuning queries with a relevant session in the pool, 6 have all of
  them in the reserved corpus, 23 none, 184 some **[R]**. The reserved figures therefore come from a second run of
  the harness, the same queries with **candidates restricted to the reserved corpus**: 215 of the 216 scored
  tuning queries and all 96 scored held-out queries keep at least 20 candidates; 418 of S's 1,219 targets are there.
- 4,209 of the 4,368 training sessions are still of families with a corpus session: a trained arm's whole-corpus
  figures are on mostly familiar families, as on the day of deployment; the reserved ones, as the archive grows.

### 3.3 Passages

A passage is a piece's text as stored. Left out **[D]**: (e); a text that is empty after stripping; a repeat of an
earlier passage; a text that holds a multimodal placeholder; a text of more than 2,048 tokens under the document
prompt. On the hundred sessions: 32,995 pieces, 3,924 by (e), 1 empty, 135 repeats, 28,935 left (87.7 %) **[R]**
(`student/plan/pool_estimate.py`); over 1,687,467 pieces about 1.48 million. All of them are the random passages.

**Groups for L [D].** A passage's group is its family, written into the builder's `url`: L never takes a passage
of the positive's group as a negative (adjacent pieces and a root's copy of a sub-agent's text are not wrong
answers). A text that occurs in more than one family (119 of the hundred's 32,128 distinct texts) is a group of
its own and no query is written from it; it can therefore be a negative for any query, one of its own families'
among them (corrected: 12.5); otherwise the builder would join whole families. A passage enters the
builder's pool as a further "returned passage" (rank 2 and up, never the positive) of a query of its own family
(amended: 12, A8).

### 3.4 Queries for training

Written by the model that wrote slice S (`Qwen3-30B-A3B-Instruct-2507`, vLLM 0.32, in process, `local_llm.py`),
**not with the prompt of slice S** (id `1bd3b3a4d8ba02e9`): four fixed prompts of other wording and other kinds
(ids `620e18821960945c`, `e98696885faaee21`, `1fed146f68d53a85`, `fe9622e1960229da`). A prompt is the first
sentence, the kind's paragraph and its lines, then the passage between `<excerpt>` and `</excerpt>` lines; ¶ is a
line break, and an empty line stands before the paragraph, before its first "-" and after its last.

    The text between the <excerpt> tags is one excerpt of the stored record of a software work session: messages
    of an engineer and of a coding agent, source code and the output of commands.
    [question] Write one question that this excerpt answers and that somebody on the team could ask long after the
    session. ¶ - One complete question of 8 to 20 words, ending with a question mark. ¶ - In the language the
    excerpt's prose is written in. ¶ - In your own words: never more than three consecutive words of the excerpt.
    ¶ - Do not refer to "the excerpt", "the session" or "the record". ¶ - Give the question and nothing else.
    [keywords] Write the keywords somebody would type into a search box to get back to the work this excerpt shows.
    ¶ - 2 to 5 words, no sentence, no punctuation marks. ¶ - They name what the excerpt is about (the component,
    the tool, the fault or the decision), not words that fit any session. ¶ - Never more than three consecutive
    words of the excerpt. ¶ - Give the keywords and nothing else.
    [string] Choose the one string of this excerpt that somebody would paste into a search box to find where it
    was dealt with: the distinctive part of an error message, an identifier, a file path, a command with its
    option, or a configuration key. ¶ - Copy it exactly as the excerpt has it, on one line, at most 60 characters.
    ¶ - It must be particular to this work: not a word of everyday language and not a name every project has.
    ¶ - If the excerpt has no such string, answer NONE. ¶ - Give the string and nothing else.
    [instruction] Write one request to the archive's assistant that should lead it to the session this excerpt is
    from. Begin with "Find the session in which" and say what was done, decided or found out here. ¶ - One
    sentence of 10 to 18 words, in English. ¶ - In your own words: never more than three consecutive words of the
    excerpt. ¶ - Name what is particular to this work. ¶ - Give the request and nothing else.

- **Sources and mix [D]**: passages of at least 400 bytes (as slice S) whose text occurs in one family; per
  session a seeded draw of at most 200, so that one long session cannot fill the set (13,601 sources in the
  hundred sessions, about 560,000 in 4,125); each source gets one of the four kinds by a seeded draw, equal chances.
- **Filters [D]**. Question, keywords, instruction: the benchmark's `written_query` and `copies_too_much` (more
  than three consecutive words of the passage), and the form: 5 to 25 words and a final question mark; 1 to 6
  words; 8 to 24 words beginning with the fixed five. String: 4 to 80 characters that occur in the passage
  character for character; `NONE` drops the source; and a string is dropped when it occurs in more than 3 of
  20,000 seeded passages of other families (a common string would have unmarked right answers among the
  negatives). A failed answer is written once more with the benchmark's second sampling (temperature 0.7, top-p
  0.9, fixed seed), then dropped. Queries with equal text are one.
- **Never a real query**: a written query whose text equals a query of the benchmark, of either split, is dropped;
  the comparison is of the stored ids (a hash of service and text), so no held-out text is read (amended: 12, A3:
  tuning queries only, by text).
- **Timing [R]** (`student/plan/student_queries.py`, 960 sources of the hundred sessions, one GPU): kept 812
  (84.6 %): question 220 of 240, keywords 228, string 214, instruction 150 (87 first answers outside 8 to 24
  words). Median length in bytes 65, 27, 28 and 142 (the real queries: 25 for Chronicle, 111 for Haystack). 960
  first answers in 9.7 s, 215 second ones in 2.5 s, 2 to 3 minutes of loading: about 2 GPU-hours for 560,000.
- **What a written query is worth [R]** (toy, 390 queries among 5,987 passages): the source is the nearest passage
  for 47 % of them by the teacher and 50 % by the start at 768 (instruction 71 and 77, keywords 54 and 58, question
  45 and 46, string 19 and 21): neighbours of the source's family are as good an answer, hence the groups of 3.3.

### 3.5 Teacher vectors

Qwen3-Embedding-8B (the snapshot `1d8ad4ca…` the benchmark used) over every query and passage row of the corpus
file, by the harness's `embed.py --family reference`, unchanged: before a query "Instruct: Given a search query,
retrieve passages of engineering work sessions (conversations, code and tool output) that are relevant to the
query", a line break and "Query: " (`benchmark_eval.py:38–39`); nothing before a passage; the last token's state,
normalised (`embed.py:76, 103`); weights in bfloat16; nothing cut; 4,096 dimensions as 2-byte floats. The tables
are written from the corpus file, so a row's teacher and student read the same text. The benchmark measured 61.0
pieces/s a GPU (1,858,117 pieces in 30,447 GPU-seconds): 1.48 million passages are 6.7 GPU-hours, the queries
about 0.5. The anchor rows' teacher vectors are copied from N's stage-1 array by its own merge and are not used.

### 3.6 Stated limits

- **What stays shared with slice S**: the writer model and its habits of paraphrase; the archive (3.2); the form of
  a source. Not shared: the prompt, the kinds and lengths of the queries (S: 6 to 14 words), the passages (no
  session of the corpus, no equal text). **Therefore** the confirming measure can show for a trained student that
  it has not lost the ability to find the session a paraphrase was written from, and on the reserved corpus that
  it has it for families none of whose sessions was trained on (corrected: 12, A5). It cannot confirm a gain on
  real queries: a gain on S can be the student having learnt the writer. The claim rests on the primary measure.
- **The judge is the writer's model.** An arm trained with L has learnt which passage that model takes to fit a
  query, and the same model grades its results. K's queries are that writer's too: what K does not learn is which
  passage a query was written from (corrected: 12, A6). The report gives both side by side (10.8).
- **Haystack's records are not trained on** (the guard's corpus). Pieces of sessions do hold the output of tools,
  among it text of records, so the guard's text is not unseen; part B counts the passages that hold a description.
- **Never seen in training, embedded in production**: Haystack's records as titles, descriptions and single tags
  (median 11 bytes a chunk); Manure's artifact metadata (name, manifest paths, tags, host and project path);
  the bodies of Blabber's chat messages; Chronicle's Historian episodes; texts with a multimodal placeholder. The
  anchors and the general screen (7.4) are what speaks for them.

## 4. The arms

Every arm: the start; N's flags of its K and LK runs (`--kl-weight 1 --mse-weight 5` for the anchors,
`--retrieval-kl-weight 1 --retrieval-mse-weight 0`, both temperatures and `--label-tau` 0.05, `--lr 1e-5
--warmup-frac 0.05 --epochs 1 --pairs 256 --docs 512 --sym 256 --cls 128 --clu 128 --token-budget 102400`, encoder
`graphed`); anchors on about 460,000, 230,000 and 230,000 rows of the stage-1 corpus; differing from N: `--max-len
2048`, `--positive-k 1`, and 2,000 written queries kept out of training for the trainer's agreement report
(amended: 12, A8: with their 2,000 source passages).

| Arm | Retrieval block | Weights of 768, 512, 256, 128 | Seeds | Steps, wall time on one GPU |
|---|---|---|---|---|
| K | divergence to the teacher alone (`--label-weight 0`) | 1, 1, 2, 2 | 1, 2 | about 1,800; 67 min |
| LK | K and the contrastive term on (written query, its source passage) (`--label-weight 1`) | 1, 1, 2, 2 | 1, 2 | the same |
| LK128 | as LK | 1, 1, 1, 4 (N's) | 1, 2 | the same |

- **Weights [D].** The rule is read at 256 and the same checkpoint's 128 is reported: both get twice the weight of
  768 and 512, which must stay usable (the final test scores the checkpoint at 768). N's own evidence is that the
  weight is a weak lever: its stage-1 pilot found no rise at 128 with the weight of 128 (final report, H2). LK128
  takes N's weighting unchanged and shows what 128-first gives at 128 and costs at 256 on our data.
- **One epoch at 1e-5**: N's values; the steps are fewer than N's 3,886 because the pairs are, and a second epoch
  would repeat them. **Seeds** set the order of queries and the random passages: two a recipe, so that every
  figure of the choice has a seed-to-seed spread beside its interval over queries (10.4). The plan expects LK to
  be chosen **[I]**: in N's runs it added most on the target and kept K's general quality.
- Six runs side by side on six GPUs. No arm is added after results are seen, but by the coordinator's word
  (reported). (Amended: 12, ruling 11: an arm is never added.)

## 5. Selection, on the tuning split only

- **Scoring.** Each of the six checkpoints (its `model/`, loaded as the benchmark loaded `student`; amended: 12,
  ruling 6: its delivered form, made before it is scored; and A7: no figure over an ungraded pair) is a model of
  the harness in the benchmark's run `tuning`: `embed.py` over the same corpus table and the query tables R, T, H
  and S, `rank.py --arms widths`, `pool.py`, `judge.py` (the store grades only pairs it does not hold), then
  `measure.py` over **every** arm again on the enlarged pool, as when the reference arm joined (the benchmark's
  `results/` are copied aside first). A new script applies the harness's `within_bounds` and `guard_holds` to them.
- **The rule, unchanged**: difference to `eg2-768` over the same queries, paired bootstrap; primary R+T nDCG@10 at
  least −1.0 with the interval's lower end at least −2.0; confirming S recall@10 of the target, the same bounds;
  guard H nDCG@10, the interval not entirely below zero.
- **The reserved run** (`tuning-reserved`): the same queries with candidates restricted to the reserved corpus
  (3.2), ranked, pooled, graded and measured in a run of its own.
- **The choice [D].** A recipe is eligible when the 256 arm of **each** of its seeds holds all three conditions,
  and (10.2) when the mean over its seeds of the primary difference at 256 on the reserved run is at least −1.0.
  Among eligible recipes the one with the largest mean over seeds of the primary difference at 256 (whole corpus)
  is chosen; **its seed-1 checkpoint is the chosen checkpoint**, so that no seed is picked by its score. If no
  recipe is eligible, none is chosen and the unit reports that; the final test is then not scored by this unit.
  (Amended: 12, A11: the clustered interval is reported beside; A12: a recipe short of a seed or of the reserved
  run is not eligible.)
- The same checkpoint's 128 is reported with the same three conditions, not chosen separately. The choice is
  written down (recipe, weights' SHA-256, the figures; amended: 12, A4: every file of the delivered directory)
  before the final test. The tuning figures of a trained arm
  are for choosing only: a tuning query was asked before part of the training text was written, and its family's
  sub-agents may be trained on (3.2). The final test has neither. (Amended: 12, A2: a training passage can hold
  the text of a later query; counted, and the figure shown both ways.)

## 6. The final test, scored once, by the coordinator's word, after the choice is recorded

- **Queries.** The benchmark's held-out queries (24 of Chronicle, 74 of Haystack; 22 and 74 have at least 20
  candidates today) **and** every query of a search call made from 2026-12-05T01:00:00Z until a new scan of the
  transcripts that precedes the scoring (the benchmark's definitions; the scan writes to a directory of its own,
  so the benchmark's split is not drawn again). Dropped: a text that equals a tuning query or a written training
  query; a query asked in a session of this unit, which asks none. Candidates by the benchmark's time and family
  rule with the new scan's times, over the same export of the corpus. (Amended: 12, A3 and A4: the window ends
  2026-12-08T01:00:00Z (amended: 12.10); the campaign's calls are removed; equality is of folded text, whatever the
  service.)
- **How many, how wide.** Counted **[R]** (`student/plan/count_later_calls.py`, 13:30Z; corrected 2026-12-06: it
  said "without reading them", and the count parsed the later calls' records and the rows of the benchmark's
  dataset of queries in memory, and printed counts alone: A3): 25 calls and 25 distinct queries in the first 12.5
  hours (6 of Chronicle, 19 of Haystack; 8 from sub-agents; none equals a query of the benchmark), about 48 a
  day. The paired difference of `student-256` to `eg2-768` has a
  standard deviation of 21.4 points over the 216 tuning queries (`student/plan/interval_widths.py`): **the 96
  held-out queries alone give ±4.3 points**, too wide to decide on unless the difference is above +2.3; about 190
  queries two days after the limit give ±3.0; 440 would give ±2.0. (Amended: 12, A11: these are estimates for
  independent queries; the verdict's interval resamples clusters.)
- **Slices**: R′ (Chronicle's queries), T′ (Haystack's on the corpus), H′ (Haystack's on its records), and **S2**,
  a new synthetic slice: 3,000 pieces **[D]** (the benchmark drew 1,500) by seed 20261207 from the corpus's pieces
  of 400 bytes or more without those drawn for S, with slice S's prompt and sampling: about 2,400 queries, ±1.6
  (amended: 12, A6).
- **Arms**: stock at 768 (the baseline) and 256; the chosen checkpoint at 768, 256 and 128; the October student at
  256; the index over the 256 prefix of stock 768 (`eg2-256>768`); the teacher at full width; the random control.
  The harness ranks every width of a model; the pool holds every list it wrote and the tables give them all.
  (Amended: 12.8: the nine arms and the seventeen lists are held by the manifest; none can be added or left out.)
- **The rule**: the same three conditions on these queries (primary R′+T′, confirming S2, guard H′), read for the
  chosen checkpoint at 256 and reported for it at 128. **The reserved run** of the same queries (candidates in the
  reserved corpus) with **S2r**, 3,000 pieces drawn from the reserved corpus alone: the same figures, beside them.
  (Amended: 12, A5, A6, A7 and A11: the conditions are read on the clustered interval, over graded pairs only.
  Amended: 12.8, the owner's decision of 2026-12-06T00:37:36Z: the conditions must hold by the first judge's
  grades and by the grades of the judge of another family; a third judge's figures are printed beside.)
- **Reported whatever the outcome**: every arm's figures with intervals in both runs; R′ and T′ apart; the
  held-out queries and the later ones apart; the counts of queries scored and left out (fewer than 20 candidates,
  an ungraded pair, nothing relevant in the pool: likelier for the later queries, whose subject may be newer than
  the export); the benchmark's controls; and, counted afterwards, the training passages that hold a query's text.
- **Once**: the script that lays out the run `final` refuses without the recorded choice and when the run exists
  (amended: 12, A4: a manifest, and only an identical resume; 12.8: the scoring reads the manifest, computes it
  again and writes its result once).
- **What "passes" means.** At 256: on queries asked after everything the student was trained on, its 256-dimension
  vectors are within the rule's bounds of the stock model's 768 on the real queries, on fresh paraphrases and on
  Haystack's records; the benchmark then holds nothing against storing 256 with this student, and the reserved run
  says whether that also holds for families none of whose sessions was trained on (corrected: 12, A5). At 128: the
  same for its first 128 coordinates. (Amended: 12, A6, A7 and A10: by this judge; over the queries for which the
  measure is defined; offline, on the sample, by exact search. Amended: 12.8: by the grades of two judges, each
  by itself.)
- **If the interval is too wide** (the conditions do not hold and the primary interval still reaches −1.0): the
  unit reports "not decided at this number of queries", with the difference, the interval and the number of
  queries that would give ±2.0: an outcome, not a failure. A loss is "shown" only if the interval lies below −1.0.
  (Amended: 12, A11: the three outcomes are worded apart.)

## 7. Controls of the training itself

1. **Inputs.** On a seeded 20,000 rows of the real corpus file: N's `tokcache.py verify`, and the cached ids
   against the harness's tokenization, as in the toy (none of 6,377 differed). A difference stops the run.
2. **A run that changes nothing reproduces the October figures**, before the six runs start. 20 steps at learning
   rate 0 over the real data, saved by the trainer: its tensors must equal the start's bit for bit (toy: 413 of
   413); and its directory, embedded in the benchmark's six shards and ranked as a model of the harness, must give
   the benchmark's `student` arms again: the same top lists for at least 99 % of the tuning queries of each slice
   at each width (two embeddings need not agree to the bit **[I]**), and R+T nDCG@10, S recall@10 and H nDCG@10
   within 0.1 point. Else the trainer's loading, prompts or saving differ from the harness's: stop.
   (Amended: 12, A9: four controls in its place; the reproduction over the whole corpus is dropped.)
3. **Each run**: the losses the trainer logs (every tenth step and the last; it tests no step's loss) are finite;
   the trainer's agreement report, which samples the held-out rows of each block (for retrieval the held-out
   queries and passages together, at most `--agree-items` of them): the rank correlation with the teacher's
   similarities over random pairs and, for the sampled queries among the sampled passages, the share of the
   teacher's ten nearest in the student's ten and hundred, at each width (corrected: 12, A9).
4. **The general screen of N** for the chosen checkpoint and, in the same environment, the start: 27 tasks of
   MTEB(eng, v2) (5 retrieval, 6 classification, 3 clustering, 2 pair classification, 1 reranking, 9 similarity,
   1 summarisation) at the four widths, by `eval/mteb_multidim.py` with caches and results under `student/`;
   about 25 minutes a checkpoint on one GPU **[I]** (from the times in N's reports). It is **included**, as a
   reported figure without a threshold (N set none): mean over tasks, over types and retrieval at 256 and 128
   against the start (N's figures of it at 256: 70.00, 62.39, 40.49), and every task that falls by over a point.
5. **The harness's controls** come with every measurement (random ranking; the baseline against itself, exactly 0).

## 8. The budget

| Stage | GPUs | Wall hours | GPU-hours | Measured by |
|---|---:|---:|---:|---|
| Scan, list, export of 4,125 sessions (about 23,000 requests) | – | 0.8 | – | 100 sessions: 487 requests, 48.7 s |
| Passages; about 560,000 queries and 22 % second answers | 6 | 0.5 | 2.6 | 960 answers in 9.7 s |
| Builder, token cache, merge; the anchors' vectors | 1 | 0.6 | 0.2 | N's logs (815 s, 248 s); the toy |
| Teacher vectors: 1.48 million passages, 0.47 million queries | 7 | 1.0 | 7.2 | the benchmark: 61.0 pieces/s a GPU |
| Control run and six training runs | 6 | 1.3 | 6.9 | the toy: 2.26 s a step |
| Tuning split: 7 models (corpus 1.8 GPU-hours each), ranking, judge, measures, reserved run | 7 | 3.0 | 14.5 | the benchmark's section 8 |
| General screen: the chosen checkpoint and the start | 2 | 0.5 | 0.8 | N's reports |
| Final test: queries of four models, S2 and S2r, ranking, judge, measures, both runs | 2 | 1.2 | 1.5 | the benchmark's section 8 |
| **Total** | | **about 9** | **about 34** | |

That is 34 of the 168 GPU-hours a day of seven GPUs holds; the rest is reserve (10.8). A GPU is taken only when
`nvidia-smi` shows no memory in use on it; a stage waits otherwise; GPU 0 is never used. **Cut first when a stage
overruns**: the second seeds (LK128's, K's, then LK's); the LK128 arm; the general screen; the reserved run of the
tuning split (the final test keeps its own). Never cut: controls 1 and 2, K and LK at seed 1, the final test.
(Amended: 12, A12: nothing the choice needs is cut; this order is withdrawn. Amended: 12.8: the final test has
three judges, and its GPU time is estimated again there: 8 to 10 GPU-hours.)

## 9. Where the code lives

- **The trainer is N's and is not copied.** Part B runs it from a work tree of N on jade (`student/src/`), not
  from N's main checkout, so that an edit there cannot change a running job; the commit is recorded with every
  run. **One change is needed**, on N's local branch `b3-domain-stage` (from `5cec312`, not pushed, one commit):
  `build_fq_corpus.py build --keep-trailing-whitespace`, with its test beside N's `fast/tests/test_fq_corpus.py`;
  without the flag the builder does what it did. A further need found in part B is a further commit, reported.
- **New code for the services' data lives in `scripts/embedding-benchmark/`** of this repository, as `student_*.py`
  with `test_student_*.py`: the benchmark's directory is the precedent, holds no code of N, and the new scripts
  call its modules (`export_chronicle.read_session`, `store`, `benchmark_eval`, `local_llm`, `embed.py`). Proposed:
  `student_sessions.py` (the rules of 3.1, the export), `student_data.py` (pure: passages, groups, kinds, filters),
  `student_queries.py` (the writer), `student_corpus.py` (the builder's input table; the harness's vectors as the
  merge's shards), `student_rule.py` (verdicts, the choice), `final_prepare.py` (section 6's runs); the scripts of
  `student/plan/` are their first versions. Launchers (detached, a status file and a log) under `student/env/`.
  (Amended: 12.4.)
- **Checkpoints and every derived file** under `student/` (`train/<arm>-s<seed>/`); about 100 GB in all.

## 10. Open, for the coordinator

(Ruled on 2026-12-05: 12.1.)

1. **The reserve of families (3.2).** (a) None: 6,171 training sessions, and the final report cannot show
   familiar and unfamiliar families apart (254 corpus sessions). (b) A third reserved, as planned: 4,368 sessions,
   1,532 corpus sessions; costs 1,803 sessions and two more runs of ranking and judging (0.5 GPU-hours).
   (c) Every asking family reserved (the family reading of rule (b)): 3,091 producer ids at most, 2,297 corpus
   sessions, and the busiest recent families all leave training. **Recommended: (b).**
2. **A fourth condition for the choice (section 5)**: the primary difference at 256 on the reserved run at least
   −1.0 (its point value; the interval is reported). Without it the brief's proposal stands as it is, and an arm
   that gains only on familiar families can be chosen. **Recommended: with it.**
3. **The change to N (section 9)**: keep trailing white space, or train on stripped passages with N unchanged
   (22.5 % of the pieces then differ from what production embeds). **Recommended: the change.**
4. **Seeds**: two a recipe (six runs) or two for LK only (four runs; saves about 6 GPU-hours, and K and LK128 are
   then eligible on one seed). **Recommended: six.**
5. **When the final test is scanned, and whose queries count.** Each day adds about 48 queries; 440 would give
   ±2.0. Queries of this unit's sessions are left out; whether the coordinator's own sessions' queries count is the
   coordinator's to say. **Recommended: scan no earlier than two days after the limit; count the coordinator's.**
6. **The delivered directory.** `model_max_length` in `tokenizer_config.json` would be 2,048; the stock model has
   none, and a server whose limit is higher may refuse the checkpoint **[I]**. The launcher's identity of weights
   (`nix/pkg/chronicle/model-runtime.py:34–35`) is over a repository, a 40-digit revision and the files' SHA-256:
   a local checkpoint has neither of the first two. A serving check under the model server's vLLM is not in the
   brief. **Recommended: the stock value of the limit; the coordinator names repository and revision; one serving
   check of the chosen checkpoint (minutes on one GPU) before the report.**
7. **Additions of this plan that remove data**: rule (e) (about 12 % of the passages), one session a producer id,
   at most 200 sources a session, a written query equal to a real one dropped. **Recommended: as planned.**
8. **The unused budget** (134 GPU-hours): more recipes would be chosen among on the same 216 tuning queries.
   **A second judge model** would remove the dependence of 3.6 and needs a download the owner has not approved.
   **Recommended: neither now; both stated in the report.**

## 11. What was run for this plan, and the evidence

All on 2026-12-05, 13:10 to 14:01 UTC; scripts and outputs (aggregates) in `student/plan/`, logs in `student/logs/`.

- Reading only: the transcripts' frame and the sample (`frame_counts.py`, `holdout_counts.py`: of a held-out
  query only its time, family and the call's filters, as the benchmark's `dataset_counts.py` uses them); the
  corpus's token lengths (`token_lengths.py`); the tuning run's per-query values (`interval_widths.py`); the later
  calls (`count_later_calls.py`: hashes a call's text in memory to tell queries apart, writes nothing, prints counts).
- The team's Chronicle, read API: 8,430 and 12,328 requests for the listing, 487 for the hundred sessions.
- GPU 7 only, about 18 minutes of jobs in all: the writer twice (480 and 960 sources); the toy chain (teacher and
  start vectors of 6,377 texts, anchors, 40 and 3 steps). Its weights are deleted; no process of ours holds a GPU.
- Not run: any training beyond the toy; any evaluation of a student arm; control 7.2 on the real data. **The
  held-out queries and the queries after the limit were not embedded, ranked, graded or printed**; they were
  counted. (Corrected 2026-12-06: this said "not read", and counting them parsed their rows in memory: A3.)
  N was not changed: no branch, no work tree, no file. This unit made no search call of the two services.

## 12. Rulings and amendments (2026-12-05)

Written on 2026-12-05 from 15:10 UTC, after the coordinator's rulings on section 10, a review of this plan by a
second model family (twelve findings) and the coordinator's classification of them, and **before any student was
trained or scored**. Sections 1 to 11 stand as they were committed (`3665c524f`), so that what was fixed before
the review can be told from what came after: a sentence that this section replaces carries "(amended: 12, …)",
and two sentences that were wrong are corrected where they stand (3.6 on K; 7.3 on the agreement report and the
losses). Where this section and an earlier one differ, this one holds. A1 to A12 are rules of part B; each names
the script that holds it (all in `scripts/embedding-benchmark/`, with `test_*.py` beside; 12.4).

### 12.1 The coordinator's rulings on section 10, and four more

1. **Reserve (10.1)**: a third of the families, as planned (b); which residue, and why: A5.
2. **Fourth condition (10.2)**: with it: the mean over a recipe's seeds of the primary difference at 256 on the
   reserved run is at least −1.0; part of the choice, fixed before any result.
3. **Trainer (10.3)**: the one change is made, on N's local branch `b3-domain-stage` in a work tree under
   `student/src/`, never pushed; the owner is told that N got one local commit (12.2).
4. **Seeds (10.4)**: six runs, two a recipe.
5. **Final test (10.5)**: its later queries are those of calls from 2026-12-05T01:00:00Z until
   2026-12-08T01:00:00Z (amended: 12.10), an end that nothing seen afterwards moves; this campaign's own queries do
   not count (A4).
6. **Delivered directory (10.6)**: the tokenizer's limit as the stock snapshot's; made from a run's `model/`
   before the run is scored, and it is what is scored; no repository named; one serving check (12.2, A4, A10).
7. **Additions that remove data (10.7)**: as planned.
8. **Unused budget (10.8)**: neither more recipes nor a second judge now; both are stated in the report.
9. **Amended, not rewritten**: this section.
10. **Stops**: a message after stage 1 (data, vectors, controls), going on unless a control fails; the committed
    tuning report and a stop after stage 2; stage 3 by the coordinator's word, not before 2026-12-08T01:00:00Z
    (amended: 12.10).
11. **Cuts**: section 8's order as A12 amends it. An arm is never added.
12. **GPUs**: 1 to 7, each only when `nvidia-smi` shows no memory in use on it, never GPU 0; a stage that finds
    one taken waits for it or goes on with fewer.

### 12.2 What stage 0 established

All **[R]**, 2026-12-05 15:15 to 15:57 UTC, no GPU; private files under `student/` (`scans/`, `chronicle/`).

- **Scan 1** (15:15:58Z; the benchmark's reader over every transcript of this host): 12,784 files, 11,628
  sessions; every file has a session id and a timed record, none changed while it was read. **No session has
  files under two roots.** 21 files name a parent session, 14 of them a scanned one.
- **The list** from scan 1: the rules remove what 3.1's table says (647, 12, 49, 1,551; no session for a file
  without a time or changed while read); 6,171 pass, 4,368 after the reserve (A5), of 4,125 producer ids and 205
  families. One session a producer id: 4,118 (7 producer ids have no indexed session), 1,687,467 pieces.
- **The export** (`export_chronicle.py`, unchanged, `--data-dir student`; 15:24:03Z to 15:55:51Z): the 4,118
  sessions, 1,687,467 pieces, 23,069 requests, 1,908 s, none failed. Part A's hundred are kept apart, unused.
- **Scan 2** (15:56:00Z): 12,794 files, 11,638 sessions; one file changed while it was read, of no listed session.
- **What is kept** (A1): all 4,118 sessions; in both scans each has the same files (3,933 have one, 185 two to
  six), sizes, modification times and last timestamp, the latest of them 2026-12-01T21:22:53Z, twenty minutes
  before the cut. All 1,687,467 pieces name a record of their session's files that is timed before the cut;
  none is unmatched or untimed, and every export names its listed producer id and as many pieces as were listed
  (on 40 of the sessions, a cut at the session's median time leaves out half of the pieces: the test can fail).
- **The reserved corpus** after A1: 1,532 sessions (645,883 pieces): 1,324 (551,725) of the 87 reserved families
  and 208 (94,158) of other families without a training session. 2,415 sessions are of families with one; 6
  have no transcript on this host, hence no family, and are no query's candidates in any run.
- **The trainer's change** (ruling 3): N's commit `1461738` on `5cec312`, `build_fq_corpus.py build
  --keep-trailing-whitespace` with its test; N's eight builder tests pass. Nothing else strips: N's token cache
  keeps a text's trailing white space (seven public strings; its ids equal the tokenizer's own).
- **The stock tokenizer's limit** (ruling 6): the stock snapshot's `tokenizer_config.json` has `model_max_length`
  1e30, which is no limit; the member is not absent, as section 2's "none" was read. The delivered directory takes
  that value. A trained directory is the text-only form the trainer saves (the start's is: no vision or audio
  configuration, no `preprocessor_config.json`, no `tokenizer.model`); whether a server loads it is A10's check.
- **The campaign's family** in scan 1: one root, 48 sessions, its first record at 2026-12-04T23:29:57Z, before
  the benchmark's limit. 5 of the 98 held-out queries (1 of Chronicle's, 4 of Haystack's) were asked in it (A4).

### 12.3 The amendments

**A1. Rule (c) on what is exported** (`student_sessions.py scan`, `list`, `keep`; the rules in `student_data.py`:
`exclusion`, `unstable`, `piece_verdict`). The transcripts are scanned before the list is made and again after the
export. A session is listed only if, in the first scan, every file of its producer id has a timed record, none
changed while it was read and its last timestamp is before the cut; it is kept only if the second scan shows the
same files with the same sizes and modification times, the same last timestamp and the same family. A session
without a time, with a file that changed while it was read, or missing from either scan is left out and counted.
**Pieces can be matched to the transcripts [R]**: a piece carries the id of the transcript record it was cut from
(`spans[].messageId`; one span a piece). In the hundred sessions of part A all 32,995 pieces match a record of the
files of their producer id (91 sessions have one file, 9 have two to five), each id with one time, none at or
after the cut (32,548 message records, 243 custom messages, 204 compactions). So the rule is the stronger one: **a
piece of a kept session is trained on only if every record it names is found and is timed before the cut; a piece
that cannot be matched is left out and counted**; and an export that names another producer id than the list
leaves its session out. The match is of ids and times, not of text: the stored view is redacted and rendered (of
8,696 pieces of 30 of those sessions, 6,601 are found whole in one string of their record, 1,068 by their first
48 characters, 1,027 not).

**A2. Query text in training passages: counted, and shown both ways** (`student_audit.py`). With the tuning
results: the number of training passages that hold the text of a tuning query, and of queries so held, by the
query's length in words (1, 2, 3, 4 to 5, 6 to 9, 10 and more); texts are compared in the harness's folded form
(`benchmark_eval.holds_folded`: case folded, every run of white space one space). With the final results: the same
for the final test's queries, and the primary figure twice: over all scored queries (the verdict) and without the
queries whose text a training passage holds. No passage is removed for it and no family is excluded.

**A3. Nothing of a held-out query is used before the final test** (`student_queries.py`; `final_prepare.py`).
Training side: a written query is dropped when its folded text equals that of a query of the tuning run (its
tables R, T, H and S) and for no other query; 3.4's comparison with the ids of both splits is withdrawn (it was
never run). Final side, after the choice is recorded: a test query whose folded text, whatever its service,
equals a tuning query, a query of slice S or a written training query is dropped and counted by reason. **Read of
held-out queries so far**, for counts only (section 11; 12.2): their times, asking sessions and families, their
calls' filters, and their ids as keys (once also against the hashes of the later calls: none equal). (Added
2026-12-06: and the parse in memory of 12.9's point 8, by the lookup of the tuning queries' clusters. Each of
these readings parsed whole rows or records in memory, their text among them: the count of the later calls
(section 6), which hashed each later call and read every row of the benchmark's dataset of queries; stage 0's two
scans, which parsed every record of every transcript and kept no call; the list's rule (b), which took the asking
sessions from the benchmark's table of calls, to leave those sessions out of the training. No text of a held-out
or later query was embedded, ranked, graded, printed or written, and no figure of a model rests on one.)

**A4. The final test's window and its one run** (`final_prepare.py`). Its queries: the benchmark's held-out
queries, and the queries of calls made from 2026-12-05T01:00:00Z until 2026-12-08T01:00:00Z (amended: 12.10),
read by a scan made
after the window's end into a directory of its own. The campaign's calls (every session of the coordinator's
family, a component of that scan as in A5) are removed **before** queries of equal text are made one, in both
cohorts: a held-out query that only the campaign asked leaves the test (at most the 5 of 12.2); the queries so
removed are reported with the result. The script refuses without the recorded choice. Before anything is scored
it hashes the chosen run's delivered directory again and refuses unless every file is as `student_deliver.py`
recorded it before the run was scored and as the choice recorded it. It writes a manifest that names the choice,
**every file of the delivered directory with its SHA-256** (a tokenizer or pooling file can change vectors
without a change of a weight), the scan, the query tables and the corpus export; where a manifest exists it goes
on only if every one of them is identical (a resumed run), and refuses otherwise. A report of a final run whose
identity cannot be shown withholds the verdict. "The run exists" (section 6) is replaced by that.

**A5. The reserve** (`student_data.py`: `family_components`, `reserve_order`, `reserved`; `student_sessions.py
list`). A family is a connected component of a scan: sessions with a file under the same root are one family; a
session with files under two roots joins the two; and **[D]** a session is of the family of the session whose file
its own file names as parent session (such a file begins with a copy of its parent's records). The fault was in
the key (roots joined by "|"), not yet in the data: no session of scan 1 has two roots, and the 14 parent links
(479 roots, 465 families) touch no session that passes the rules and no family of the corpus. The counts made
again on components, from scan 1 (`student/logs/list-scan-1.json`), are therefore part A's:

| Residue | Reserved families (with a passing session) | Training sessions | Producer ids | Families | Corpus sessions of reserved families | of other families without a training session |
|---|---:|---:|---:|---:|---:|---:|
| 0 | 87 (64) | 3,949 | 3,817 | 206 | 1,404 | 119 |
| **1** | 87 (65) | 4,368 | 4,125 | 205 | 1,324 | 208 |
| 2 | 86 (63) | 4,184 | 3,999 | 207 | 1,219 | 181 |

**Residue 1 is taken because it leaves the most training producer ids.** The three were compared by these counts
alone; no score of any student existed. After the export and A1 the training sessions are those of 12.2. **The
reserved corpus** is the corpus's sessions of families without a training session, of two kinds that the report
gives apart: of the reserved families, and of other families none of whose sessions is trained on (12.2). **The
reserved run** is described as what it is: a restricted ranking, the same queries among the pieces of families
none of whose sessions was trained on, with other competition and another judged pool than the whole-corpus run.
It is neither a test on unseen text (a near-copy of a text can lie in another family) nor mixed search. The
fourth condition stays on it. **Added** from the whole-corpus run, at no further cost
(`student_rule.py`): for a query's relevant sessions (grade 2 or 3 in its pool) of reserved families and for its
others apart, the share an arm's top ten holds, student against baseline with its interval; no condition.

**A6. The synthetic slices and the judge** (`final_prepare.py`). S2 and S2r are drawn by new code. S2: 3,000
pieces by seed 20261207 from the corpus's pieces of 400 bytes or more that were not drawn for S (its 1,500 draws,
not only the 1,219 that gave a query). S2r: 3,000 by seed 20261208 from such pieces of the reserved corpus that
were drawn neither for S nor for S2. Slice S's prompt, sampling and filters; a written query whose folded text
equals a query of S, of the tuning split, a written training query or a query of the other new slice is dropped,
with counts by reason. 3.6's sentence on K is corrected. **"What passes means" adds**: every grade is one local
model's, the model that also wrote the training queries and the synthetic slices; a student trained on its
queries that scores higher may find better or may be closer to what this judge prefers, and this unit cannot tell
the two apart without a second judge. The confirming measure is this writer's target recovery.

**A7. No figure over an ungraded pair** (`student_rule.py graded`, run before `measure.py`). Tuning and final:
every pair of every arm's top lists in R, T and H has a grade before a figure is read; `judge.py` is run again
until the store holds every pooled pair. The harness asks a pair once and stores an answer without a grade as
such (none of the store's 20,408 answers is one **[R]**): if a pair's answer has no grade, the verdict is withheld
and the count is reported. (Amended: 12.7: such a pair is asked again; if it still has no grade, the figures are
given under every grade it could have.) The decision figures stay the benchmark's (a query with nothing relevant
in its pool has no value). **The verdict is therefore over the scored queries for which the measure is defined**
(those with something relevant in their pool), and is worded so; the number of the others is given beside it, and
so is the figure that counts them as zero for every arm (`…_with_zero`). That leaving them out is the stricter
reading is not claimed: it holds for the mean, not necessarily for a clustered interval.

**A8. The conversion is asserted before the teacher's vectors are computed** (`student_corpus.py table`, `check`;
its rules in `student_data.py`). The pool is 3.3's. A passage whose text occurs in several families is a group of
its own, is no query's source and stays a random passage. A passage is attached (rank 2 and up) only to a query
of its own family, and only to one the builder trains on: the builder holds out the first 2,000 queries in the
order of `sha256(query_id)`, which the script computes beforehand, so a held-out query carries its source passage
alone. **Declared: the builder keeps those 2,000 source passages, and no other, out of training.** A passage of
a family that has no training query is left out and counted **[D]**. A passage of more than 2,048 tokens is left
out by the unit, so the builder cuts none. `check` reads the builder's manifest and corpus file, prints and
asserts: the pool's rows by reason; `passage_cap` with every passage under `fits`; no query and no result dropped
by the builder; the passage rows equal to the table's texts, those that end in white space as many as the
input's; the groups in one-to-one relation with the families and the texts of several families; the held-out
rows: 2,000 queries and their 2,000 sources; the longest list of results. A failed assertion stops stage 1. The
toy (section 2) is no evidence of the conversion.

**A9. The controls** (`student_controls.py`). Control 7.2 is replaced by four. (i) Saving and loading: 20 steps
at learning rate 0 on the real data leave every saved tensor equal to the start's, bit for bit. (ii) The packed
encoder: for a seeded 2,000 query rows, 2,000 passage rows and the 200 longest passages, the trainer's encoder
against the harness's vectors of the start, at each width. (iii) The targets: for a seeded 1,000 query rows, 1,000
passage rows and the 100 longest passages, the teacher array's row against a teacher vector computed anew from the
row's text. (iv) The saved directory as the harness loads it: a seeded 2,000 pieces of the corpus and its 200
longest, embedded from the delivered form of (i)'s directory, against the benchmark's stored vectors of the
start. The figure of (ii) to (iv) is the smallest cosine (the first percentile and the median are given beside).
Its threshold comes from two computations of the same rows by one path (the harness's, in other batches; for (iv)
the stored vectors and a new embedding of the start's own directory), measured first on the same sample:
**[D]** the figure may be at most twice as far from 1 as that pair's smallest cosine (amended for (ii) and (iii):
12.6). A bare "not below it" fails half of the time when the two paths agree, both being draws of one noise. The
reproduction of the October figures over the whole corpus is dropped: with (i) it repeats one checkpoint. 7.3 is
corrected in place; each run's check adds that every saved tensor is finite. A failed control stops the unit with
what it showed.

**A10. What the figures are of** (the reports' words; `student_serving.py`, written in stage 3 on the campaign's
line that holds unit U2's correction). "What passes means" says: offline, on the benchmark's sample of the
archive, by exact cosine search, with Haystack's queries carried to Chronicle's corpus; not the deployed search,
whose index is approximate and whose vectors a server computes. The serving check of ruling 6 (the model server's
launcher and the runtime `main` pins, a manifest that sends 256 dimensions and a second start for 128, the 303
texts and the measures of the U2 record's section 4, at 768, 256 and 128) stays a reported figure without a
threshold. Among its texts are public texts of more than 2,048 tokens and texts that hold a placeholder token. It
runs with an identity made for the check and named as that, or, if the launcher cannot take a local directory,
with the runtime's own `serve` and the launcher's arguments; the report says which. The report lists what a
rollout still needs: an identity for weights without a repository; the index's approximation; the served vectors.

**A11. The interval of the final verdict resamples clusters** (`benchmark_eval.clustered_bootstrap`, beside
`paired_bootstrap`, which stays as it is; `student_rule.py`). A real query's cluster is the family (A5) of the
session that asked it; a synthetic query's is the session its passage is of (by producer id). A resample draws as
many clusters as there are, with replacement, and holds every query of a drawn cluster; its value is the mean
over the queries it holds, so each scored query weighs one; 10,000 resamples, the benchmark's seed, the 95 %
percentile interval. **The final rule's three conditions are read on this interval**; the interval over single
queries is reported beside; services (R′, T′) and cohorts (held-out, later) are reported apart. The choice on the
tuning split keeps the benchmark's rule as it is (it decides what is tested, not what is claimed) and reports the
clustered interval beside. Section 6's widths are estimates for independent queries. The outcomes are worded
apart: the primary measure holds, or is not decided at this number of queries (it does not hold and its interval
reaches −1.0), or shows a loss (its interval lies below −1.0); the confirming measure holds or does not; the
guard holds or does not, and a guard that holds says only that no loss was detected: an interval that reaches
zero is not parity.

**A12. Nothing the choice needs is cut** (`student_rule.py`). A recipe is eligible only with both of its seeds
trained and scored and with the reserved tuning run; a recipe without either is not eligible. What may be cut:
the LK128 recipe as a whole, and the general screen. If time is short the unit waits for GPUs; it does not
shorten the choice. Section 8's order of cuts is withdrawn.

### 12.4 Where the code lives, as amended

| Script | Holds |
|---|---|
| `student_data.py` (pure) | families as components, the session rules, the reserve, one session a producer id, the two scans, a piece's verdict (A1, A5); passages, groups, kinds, filters, the folded form, the attachments (3.3, 3.4; A3, A8) |
| `student_sessions.py` | `scan`, `list`, `keep` (A1, A5) |
| `student_queries.py` | the writer of the training queries (3.4; A3's training side) |
| `student_corpus.py` | the pool, the builder's table, `check` (A8); the harness's tables, and its vectors as the merge's shards (3.5) |
| `student_controls.py` | 7.1; A9 (i) to (iv) and the wrong computations of 12.6; each run's checks (7.3) |
| `student_deliver.py` | the delivered form of a run's directory and the SHA-256 of every file of it (ruling 6; A4) |
| `student_runs.py` | the reserved run of a run: the same tables, candidates in the reserved corpus (A5) |
| `student_rule.py` | `graded` (A7); the conditions on both intervals, eligibility, the choice and its record (section 5; A11, A12); the shares by reserved and other families (A5) |
| `student_audit.py` | A2 |
| `final_prepare.py` | `manifest`, the gate of the one run (A4); the window's queries and A3's final side; S2 and S2r (A6) |
| `benchmark_eval.py` | `clustered_bootstrap` (A11); nothing else of the harness changes |
| `student_serving.py` | A10 (stage 3) |

(Amended: 12.8: `final_prepare.py` holds the final test's setting, its queries, its slices and the manifest's
fixed list; `student_rule.py final` the one scoring by three judges' grades; `student_regrade.py` the further
requests of a pair; `student_rehearsal.py` the rehearsals; `student_final_tables.py` the result's tables;
`student-env/stage3_jobs.py` the launcher of the final test and of a rehearsal of it.)

The scripts of `student/plan/` stay as the record of part A. N's work tree is `student/src/` (commit `1461738`).

### 12.5 After the reviewer's one check of this section

The reviewer checked this section once (2026-12-05 16:04 UTC, at `247f6904d`): eight of its twelve findings are
closed, and on the second it agrees with the coordinator's reason. Four points stayed, none of them a path into
the final test; the coordinator settled each by narrowing a claim or correcting a text. They are made here in one
commit, before stage 1 and **before any student was trained or scored**; none changes what stage 1 computes.

1. **A4**: the manifest names every file of the delivered directory with its SHA-256, not the weight files alone;
   the verdict is withheld if identity cannot be shown; the held-out queries removed with the campaign's calls
   are reported with the result (`student_deliver.py`; `final_prepare.py manifest`; `test_final_prepare.py`).
2. **A5, and section 1's row, 3.6 and section 6**: "families the student saw no text of" is now "families none
   of whose sessions was trained on". The reserved run is a restricted ranking over those families; it is
   neither unseen text nor mixed search.
3. **A7**: the verdict is stated as being over the scored queries for which the measure is defined, with the
   number of the others beside it; the reason that leaving them out is the stricter reading is withdrawn.
4. **3.3**: L's mask is of the positive's group, not of its family: a text of several families is a group of its
   own and can be a negative for a query of one of its own families (`student_data.group_of`). The share of the
   pool that such texts are is given with stage 1's counts.

### 12.6 A9, the threshold, amended 2026-12-05 after a rehearsal on the trial corpus

Stage 1's whole chain was rehearsed on a trial corpus of 100 of the kept sessions (10,970 queries, 29,982
passages) before any real control ran **[R]**. There 7.1 held (none of 20,344 rows differed; N's own check: none
of 20,302), (i) held (413 of 413 tensors equal) and (iv)'s two sides were equal to the bit. But the pair that was
to give the threshold of (ii) and (iii), the sample embedded whole and again in two halves, is nearly one
computation: its smallest cosine was 0.99991 for the start and 1.00000 for the teacher. The controls themselves
gave 0.99964 for (ii) at 768 (0.99964, 0.99971 and 0.99975 at 512, 256 and 128; first percentile 0.99987, median
0.99994; the toy of section 2 gave the same 0.99964) and 0.99981 for (iii) (first percentile 0.99986, median
1.00000). Two computations by one path do not show what another arithmetic adds: the packed encoder's, or the
batches of the whole table. At twice the pair's distance both controls would have failed with nothing wrong.

**The coordinator's ruling, fixed on the trial corpus's figures before any real control was measured:**

1. (ii) and (iii) hold when **the smallest cosine is at least 0.999 at every width**. The same-path pair is
   reported beside it and is no threshold. (i) and (iv) stay as written (in the rehearsal (iv) was equal to the
   bit); 7.1 stays.
2. Since 0.999 is not derived from a measured noise, the controls are **shown able to fail** on the same sampled
   rows, before the real controls are read (`student_controls.py wrong`, `faults`). For (ii), the packed encoder's
   vectors against the harness's vectors of: the text under the other kind's prefix; the text without a prefix;
   the 200 longest passages cut at half of their tokens; the neighbouring row. For (iii), the array's rows against
   the teacher's vector of the neighbouring row, and of the query without the teacher's instruction (a passage
   takes none). Each smallest cosine must be below 0.999; a fault that is not below 0.99 is named as barely seen.
3. A real control below its threshold stops the unit with what it showed. No threshold is moved after a real
   control has been read. The real figures and the wrong computations' figures are given with stage 1's counts.

### 12.7 A7, an answer without a grade, amended 2026-12-05 at 21:53 UTC: before an arm's value was read, not blind

**What fired [R].** In stage 2 the judge graded 18,856 new pairs (6,459 of the whole-corpus run, 12,397 of the
reserved run); its store then held 39,264 answers. One answer, of the whole-corpus run's grading, holds no grade
(258 characters, no "GRADE"); its pair is in the pools of both runs. `student_rule.py graded` stopped both runs
before `measure.py`. A7 as written above withholds the verdict for it; the classification's A7 has the judge run
again on what is ungraded. The harness asks a pair once and never again, so the two differed, and the coordinator
ruled.

**What was known when the amendment was made [R].** The amendment was not made blind. No value of an arm had
been read: `measure.py` had not run on the judge's view of either run. But the sensitivity had been observed:
which arms the pair touches and by how much a value could move. Each run was measured in scratch copies of the
view with that pair's grade set to 0, 1, 2 and 3, and a comparison printed which values differ under the four
grades and how far, never a value
(`plan/b/impute.sh`, `impute_compare.py` in the private directory):

- Whole-corpus run: the pair is of one scored query of T and stands in six top lists, all of LK or LK128 at 768
  or 512. Of 12,122 measured values 384 differ, all of those six arms: no value of any arm at 256 or 128 depends
  on the pair.
- Reserved run: the pair stands in 13 top lists, among them LK's and LK128's at 256 (both seeds) and LK128's at
  128 (seed 1). Of 12,122 values 832 differ, 320 of them of an arm at 256 or 128; the primary difference moves by
  at most 0.04 points with the grade and an end of its interval by at most 0.05.
- K's arms, the baseline and the benchmark's arms depend on the pair in neither run.

**The coordinator's ruling, for this stage and for the final test** (`student_regrade.py again`, `figures`):

1. A pair whose answer has no grade is asked again, at most twice, with the same prompt, options and sampling,
   and the first answer with a grade is its grade (every answer is kept; readers take the last).
2. If it still has none, every figure is computed under each of the four grades, a figure that differs is given
   with its range, and a condition of the rule or of eligibility counts as held only if it holds under all four.

The count of such pairs is reported with every table. The harness's own handling (the query left out for every
arm) is not used. The amendment is admissible because of when it was made: what was measured of the pair decides
nothing about any arm. "Withheld" would have discarded a stage whose every condition may hold whatever that one
grade is; the envelope claims what holds under every grade the judge could have given and nothing more. The owner
is told of it as one of this unit's rulings that can be struck.

**Completed after the review of stage 2 (2026-12-06, before the final test's window closed) [D].** The review
found that half of this ruling had no code. It has now, and three things are fixed that the ruling left open:

- **"At most twice" is counted from the judge's store**, over every call: a pair has its first answer and at most
  two further ones, ever (`student_regrade.FURTHER_REQUESTS`, a constant and no argument). A second call, or the
  call for the other run whose pool holds the pair, asks nothing more. The passes of one store run one after the
  other: the count is read without a lock, and two passes side by side could each take the same budget.
- **The reading under each grade is the reading itself** (`student_rule.py`: `read` and `final`, by one code).
  Where pairs of a judge stay without a grade after their requests, every assignment of the grades 0 to 3 to
  them is measured (scratch copies of the judge's view, `measure.py` on both runs) and every figure that is
  reported is computed under each: the three measures with both intervals, the conditions, the figures apart, a
  recipe's eligibility. A figure that is the same under all is given as it is, one that is not with its least and
  most; a condition, an eligibility, the choice and an outcome of the rule count as held only under every
  assignment. `graded.json` says the state as it is. `student_regrade.py figures` is gone.
- **The bound, and what happens above it.** The assignments are four to the power of the number of such pairs,
  each a measure of both runs: 8 measures for one pair, 32 for two, 128 for three (a measure of a run takes six to
  eight minutes on this host and four run side by side: a quarter of an hour, an hour, four and a half hours).
  The reading is made for **at most three such pairs of a judge**. With more, that
  judge's reading is **withheld**, as the first A7 withheld it: an outcome of its own kind, named as that, not
  "the conditions do not hold". In the final test a width is then not proposed by that judge (12.8). The bound is
  a matter of cost and is declared here, before the run: of the 37,844 pairs of the tuning runs the judge of
  another family left three without a grade, and one after their further requests **[R]** (its store's log; the
  first judge left one of 39,264 and none after one further request).

### 12.8 The final test's code after the review of stage 2, and whose grades decide (2026-12-06)

The review of stage 2 (another model family, at `91df06973`) recomputed the tuning figures and the choice and
left them as they are. It found that sentences of this plan about the final test were held by the operator and
not by code. They are held by code now; the corrections were made before the window of the later queries closed
and without embedding, ranking, grading or printing a held-out query **[R]** (the lookup of the tuning queries'
clusters parsed the held-out rows in memory: 12.9, point 8). Then the owner decided whose grades decide the final
test. Both are fixed here, before the run. Where this section and an earlier one differ, this one holds.

**Which command holds which sentence [D].**

| The plan's sentence | Held by | How |
|---|---|---|
| "Scored once" (6) | `student_rule.py final` | It refuses when `student/final/final.json` exists. Before it measures, it records by SHA-256 what it reads beside the manifest's members (rankings, pools, each judge's store and log: `final.started.json`); a scoring that stopped before its result is completed only over those files as recorded, and is then the first scoring's completion; if one differs it refuses, and what is done is the coordinator's to say |
| "The verdict is withheld if identity cannot be shown" (A4) | `final_prepare.py manifest`, `student_rule.py final` | The manifest is a fixed list (below), every member required and held by its SHA-256; it takes no list of inputs. `final` reads the manifest and nothing else for what to score, computes every member again and refuses on an absence or a difference, naming it. The chosen model's tables of vectors must say that they were embedded from the delivered directory |
| "None added" (6, the arms; ruling 11) | `final_prepare.final_arms`, `final_rankings`; `final` | The nine arms, and the seventeen lists the harness writes of their models (every width: section 6), are functions of the recorded choice and no arguments. Each slice of both runs must hold a ranking of exactly those lists; `final` scores the nine arms and takes no arms |
| "The campaign's calls are removed" (A4) | `scan_transcripts.py`, `final_prepare.py queries` | The scan writes the list of the files its outputs were made from; the campaign's family is taken from that list, not from the files that exist when the queries are laid out |
| "Calls … until 2026-12-08T01:00:00Z" (ruling 5; amended: 12.10, the end is 2026-12-06T21:58:09Z) | `scan_transcripts.py`, `queries` | The scan records when it began. A scan that began before the window's end, that ended before it, that is incomplete or that has another limit is refused |
| "A text that equals … is dropped" (A3, A6) | `queries`, `write` | Every exclusion table must exist and hold as many lines as the record of the run that wrote it says; S2r reads the queries it may not repeat from S2's own table, which must be there with its record |
| "Asked again, at most twice" (12.7) | `student_regrade.py again` | Counted from the store, a constant; the launcher runs the passes of one store one after the other |
| "Every figure under each of the four grades" (12.7) | `student_rule.py` (`reading`) | 12.7's completion, above |
| "By the first judge's grades and by those of the judge of another family" (below) | `final_prepare.JUDGES`, `final` | Below |

**The manifest's fixed list [D]** (`final_prepare.manifest_now`): the recorded choice; every file of the chosen
run's delivered directory, as `student_deliver.py` recorded it before the run was scored and as the choice
recorded it; the scan's record, its list of files, its calls and its sessions; the benchmark's dataset of queries
and its record; the export's `prepare.json`, sessions and records; the exclusion tables (the tuning queries of R,
T and H, slice S, the written training queries), each as the lay-out of the queries and each written slice
recorded it; the draw of S2 and S2r; of the whole run the tables R, T, H and S with their records, the table of
cohorts and clusters, the corpus's sessions, `prepare.json` and the audit of A2; of the reserved run the tables R,
T, H and S with S's record, `reserve.json` and `prepare.json`; the identity of the corpora's export; the nine arms
and the seventeen lists; the three judges, each with its model's identity and its checked-in loading options; the
judge's prompt; the commit of the repository whose scripts score, refused while the scripts' directory has an
uncommitted change. It is written before anything is embedded, ranked or graded, and no commit is made between it
and the scoring. Not in it: the vectors (a table of vectors names the directory it was embedded from, and `final`
reads that of the chosen model's), and what does not exist yet (rankings, pools, grades: `final.started.json`).

**Whose grades decide: the owner's decision [R]** (inbox Q477, answered 2026-12-06T00:37:36Z, read by the
coordinator; it replaces "by this judge" of section 6 and of A6, for the final test only: the tuning stage's
choice is recorded and is not read again):

> Both: the rule must hold by the first judge's grades, as fixed, and its three conditions must also hold by the
> grades of the judge of another family (the large Mistral). Qwen3.8's figures are printed beside. If the two
> disagree, the student is not proposed and the report shows both.

What it means, as built **[D]**:

1. **Three judges grade the final pool**, each into a store of its own (`student/judges/<key>/`): the first judge
   (`Qwen3-30B-A3B-Instruct-2507`, by whose grades the choice was made; its plain loading); the judge of another
   family (`Mistral-Small-4-119B-2603`, **one sequence at a time**, never batched); the judge beside
   (`Qwen3.8-27B`). The prompt, the sampling and the parsing are the same for all three. Each judge's loading
   options are a checked-in file (`final_prepare.JUDGES`): unit J2's files under `judge-options/` for the first
   judge and the judge beside; for the judge of another family that unit's file of the model with one sequence at
   a time (`student-env/mistralai__Mistral-Small-4-119B-2603.one-sequence.json`), which is what the judge's view
   holds: unit J2 made that its protocol with a file of its host, and its checked-in file is of the batched use.
2. **The outcome of the rule is named for each judge and each width** (256 and 128), from the chosen checkpoint's
   figures on the whole corpus by that judge's grades alone, on the clustered interval: **the conditions hold**
   (all three, under every grade a pair without one could have); or **a loss is shown** (the primary interval lies
   below −1.0 under every such grade); or **not shown either way** (neither of the two: a primary measure that is
   not decided at this number of queries, and also a confirming measure or a guard that is not held, or a measure
   of which no query has a value; the figures say which, and the report names it); or the judge's reading is
   **withheld** (12.7's bound). The confirming measure reads no grade and is the same for every judge.
3. **The verdict of a width**: the student is *proposed* only if the conditions hold by the first judge's grades
   and hold by the grades of the judge of another family. Every other pair of outcomes is *not proposed*, and the
   result names both outcomes. Nothing is averaged or pooled across judges, and no judge's grade fills another's
   pair. The third judge's figures and outcome stand beside and decide nothing.
4. **A pair without a grade** is handled for each judge by itself, as 12.7 says.
5. **A judge's store is admitted only if its own log accounts for every answer of a pooled pair**
   (`student_rule.accounted`): a grade that reached a store without a record of its log is bound to no model and
   no loading options. The final test's queries are new, so no earlier grade can be of a pooled pair. For each
   judge, among the records of `judge/runs.jsonl` for the two runs: each names the judge's model and its
   checked-in options; the first grading sent every pooled pair of its run, and each later one exactly the pooled
   pairs of its run that no earlier one sent (a record's `pairs_sent` is the pooled pairs the store lacked); from
   the first on, the store held at each grading what it held at the one before and what that one sent (a record's
   `pairs_already_graded` is the number of pairs of the whole store); every pooled pair has an answer; the further
   answers of pooled pairs are as many as the requests of the records of asking again; no pair has more than
   three answers. Anything else is a refusal that names the judge and the count, and no result is written.
   Therefore the launcher grades every judge into part files and appends a grading to the store whole, with its
   record (`judge_parts.py grade` and `merge`): a grading that died half-way leaves nothing in the store.
6. **`final` refuses when a part is missing**: a judge without its view, with a view of another model or without
   its checked-in options, a pooled pair without an answer, a pair that can still be asked again, a store that is
   not accounted for, or a result that exists. It writes one result, once, with the three judges' figures, each
   judge's outcomes and the verdict of each width.

**A rehearsal is not the final test [D].** Every function of the final test takes a setting. The final test's
(`final_prepare.FINAL`: the window's two instants, the runs `final` and `final-reserved`, the result `final.json`,
stores admitted by their logs) is a constant, and the commands of `final_prepare.py` and `student_rule.py final`
use no other and take no argument that could name another. A rehearsal's driver (`student_rehearsal.py`) makes a
setting of its own (another window, the runs `rehearsal` and `rehearsal-reserved`, the result `rehearsal.json`)
and scratch copies of the unit's directory and of the benchmark's data directory, each marked by a file
`REHEARSAL`. The final test's functions refuse a marked directory and a rehearsal's an unmarked one; the scan's
gate refuses a scan made for another window's end; a manifest says which of the two it is of, and the scoring
refuses the other's. A rehearsal's calls and its dataset of queries are made up. (Corrected: rehearsal d's lookup
of the tuning queries' clusters parsed the benchmark's dataset of queries in memory, held-out rows among them;
12.9, point 8, says what it did and what it does now.)

**The final run's GPU time, estimated again [I].** Section 8 had 1.5 GPU-hours for the final test with one judge.
With three, and the judge of another family one sequence at a time on two GPUs: unit J2 graded 18,941 pairs by
the judge beside and by the judge of another family in 4.16 GPU-hours together (the latter in three instances),
0.79 GPU-seconds a pair for the two. The final pool of seventeen lists a slice over about 250 queries and their
reserved run is estimated at 25,000 to 35,000 pairs: 5.5 to 7.7 GPU-hours for those two judges, under one for the
first, and about one for the written slices, the queries' vectors and the rankings: **8 to 10 GPU-hours**, three
to four hours of wall time on six GPUs. The rehearsal of the whole list on made-up queries then gave this unit's
own rates **[R]** ([student-rehearsals.md](student-rehearsals.md), section 4): 7,795 pairs a judge in 2.25
GPU-hours for everything; without the loading 11 ms a pair for the first judge, 64 ms for the judge beside and a
quarter of a second an instance (two GPUs) for the judge of another family. For 40,000 pairs a judge that is 7 to
10 GPU-hours **[I]**: the estimate stands.

### 12.9 After the reviewer's check of the final test's code (2026-12-06)

The reviewer's check of 12.8's code, at `2a5407037`, said "revise, 8 blocking". Nothing in it is against a tuning
figure or the choice. Each finding was first made a case on fabricated data that fails on the code before its
correction for the reason the review names, and then corrected; the final test is not run while one is open.
What follows is declared before the final run **[D]**. Where this section and 12.8 differ, this one holds.

1. **The manifest binds the corpus's payload.** Beside 12.8's members the fixed list holds, by SHA-256, what the
   runs read of the corpus after the manifest: the texts of both services, which the pool gives the judges; the
   table of Haystack's records, by which a ranking counts a record's pieces (Chronicle's table of sessions was a
   member already); and for each of the four models that rank (the stock model, the chosen one, the October
   student, the teacher) the table of vectors of each corpus with its record: the corpora were embedded for the
   tuning run and are not embedded again. The scoring computes all of it again. It also refuses unless each
   model's query tables say that they were embedded from the directory its corpus tables were embedded from, and
   unless the reserved run's corpora and their vectors are the whole run's. About 28 GB are hashed at the
   manifest and again at the scoring **[I]**: minutes each.
2. **The training table is the choice's.** The written training queries that a test query may not equal are
   those of the table that the chosen run trained on, by that run's own records: the corpus that its arguments
   name, and the table that the builder's record beside that corpus names, with the SHA-256 of each part as the
   builder read it and the number of queries it read. `--train` must name that table: another one, however valid
   and counted, is a refusal that names both, and so is a changed part, another set of parts or another count.
   The manifest holds what binds. What no record bound before **[R]**: the table's JSON-lines twin, from which the
   final test reads the written queries, had no digest recorded when the run trained. It is tied to the parts by
   its place beside them and by the builder's count (418,025 in both), and from the manifest on by its SHA-256.
   On the real data **[R]**: nine parts, each with its recorded SHA-256; stage 1's trial table is refused.
3. **No pooled pair.** If every query of R, T and H has fewer than 20 candidates, the three slices' pools and
   rankings are there and empty. The result then: the admission counts no pair for a judge; no query of R+T or of
   H has a value; each judge's outcome at each width is "not shown either way" and the verdict "not proposed". A
   single slice without a pooled pair has no value either, and no condition that reads it holds.
4. **A store's answers are bound to the writer that appended them.** (Told to the owner: until this, one judge's
   grades standing in another judge's store were admitted.) Every grading, merge and re-asking of the final run
   goes through the unit's own writers (`final_writers.py`), which call unit J2's tools as they are and record,
   in the final run's own record (`final/appended/<judge>.jsonl`), the bytes each appended to the judge's store:
   their place, their SHA-256, the judge with its model and options, and for a re-asking each pair with the
   number of its request. A place in a file that is only appended to survives a later append. The scoring admits
   a store only if, beside 12.8's counts, every record is of this judge, the bytes at each place have the
   recorded SHA-256, every answer of a pooled pair lies in recorded bytes (its first in a grading's, a further
   one in a re-asking's that names the pair and the request), and no answer before a pair's last holds a grade.
   A part that is not the file its grading wrote is not merged.
5. **The scan refuses before its limit.** The final test's scan is a command of its own (`final_prepare.py
   scan`). Its limit is the window's end and its tree the host's two roots: constants, and neither an argument.
   While the host's clock is before the window's end it refuses before it lists or opens anything, and
   `scan_transcripts.py` itself refuses any scan whose limit is still to come. A rehearsal's scan takes no tree
   either: it scans the directory `tree` of the rehearsal's own directory, which must be that directory's own and
   hold no link, and every file of which the rehearsal's driver wrote. The two are told apart by their command,
   and neither can be given the other's tree.
6. **Exclusive claims.** A claim is a directory that the claimant creates; the creation fails if the directory
   exists, in one operation of the file system. On the data's file system (virtiofs) **[R]**: of 8 processes
   released together exactly one made the claim, in each of 150 rounds. A claim says who made it. One that exists
   is never taken over: the refusal names it, and an operator checks that its process is gone and that what it
   protects is whole before removing it by hand. Claimed are: the scoring (`final/final.claim`, before anything
   the scoring reads is read); a judge's store while a merge or a re-asking reads and appends to it
   (`judge/writing.claim`, held until what the store gained is recorded); and a run's list of jobs while a queue
   runs it (`<list>.claim`, made before a job's status is read and held until the queue's last job has ended).
   A run's list is written once, to one place.
7. **A recorded call whose filter the parser refuses is no query of the final test.** This is the coordinator's
   rule of 2026-12-06, made before any scan of the window and told to the owner, who can strike it. The parser is
   the benchmark's own, which refuses what the service refuses: a bound `after` or `before` of a Chronicle call
   that is no instant with an offset (no other argument of a call is parsed when its candidates are told). Such
   a call is removed with the campaign's calls, before equal texts are made one: a query that another call also
   asked remains, as that call's. The preparation's record counts the removed calls by kind (the bound and the
   parser's word) and, by cohort, the queries that only such calls asked.
8. **The lookup of the tuning queries' clusters reads the tuning rows alone.** What it did **[R]**: until this
   correction the lookup parsed every row of the benchmark's dataset of queries in memory, the held-out rows and
   their text among them, and used the tuning rows. It ran in the tuning stage's reading (stage 2), in unit J2's
   reading of the other judges' grades, and in each of rehearsal d's three runs. Of a held-out row nothing was
   embedded, ranked, graded, printed or written. (Told to the owner as it is.) What it does now: it reads
   `scans/scan-1/tuning-clusters.jsonl`, 224 queries in 49 clusters, a query's id and its cluster on each line
   and no text; the benchmark's dataset of queries is not opened. That table was not made by another parse: it
   is two columns of the table of tuning rows that rehearsal d wrote when it ran (its three runs wrote equal
   tables), and its ids are exactly those of the benchmark's tuning run **[R]**.
9. **"Before any figure of an arm was read"** stood in 12.7's heading and text and in the tuning report's section
   9. Both say now what the report's headline says since C5: the amendment of A7 was made before the value of any
   arm was read, and not blind. It was known which arms' top lists the pair stands in and by how much a value
   could move.

**What of the rehearsals is stale [D].** The record of 2026-12-06 is of the code before these corrections. Since
then changed: on the path of (a) and (b), the scan's gate and tree, the binding of the training table and the
count of calls removed for their filter; on the path of (c), also the launcher's list (the scan's command, the
writers, the list's place and the claims), the manifest's new members and the binding of a store's answers, which
only (c) exercises on real gradings; on the path of (d), the manifest's new members, the lookup of clusters and
the scoring's claim. All four are stale and are run again once, by the coordinator's word, after the reviewer's
check of these corrections; (c) needs GPUs. The serving check is not stale: nothing on its path changed.
(Done on 2026-12-06, on `98bfc6386`, after the reviewer's second check: all four passed at their first run; the
record's section 11 says what ran and what each showed.)

### 12.10 The window's end, by the owner's decision of 2026-12-06 (amends ruling 5 of 12.1, A4, and every line that names 2026-12-08T01:00:00Z)

- **The decision.** The owner, inbox answer Q500, recorded at 2026-12-06T21:58:09Z: "Close the window now (at the
  instant of this answer) and score as soon as the changed limit is checked; the rule's three conditions stay as
  fixed. Verdict about 2026-12-08 instead of 2026-12-09." **The window of the later queries ends at
  2026-12-06T21:58:09Z**: the second in which the answer was recorded (21:58:09.831Z), so that no call after the
  answer is taken; 44 hours, 58 minutes and 9 seconds after the benchmark's limit, where ruling 5 and A4 had 72
  hours. Where a line of this plan, of the rehearsals' record or of the tuning report says "not before
  2026-12-08T01:00:00Z", it reads: after the reviewer's check of this change, by the coordinator's word.
- **Why.** The owner's remark of that evening that the services have two users and that more real queries are not
  to be had by waiting; and the estimate below, by which the 27 hours that were left would have narrowed the
  primary interval by about 0.4 points.
- **What was known when it was decided [R].** Nothing of the final test existed: no scan of the window, no table
  of its queries, no list of jobs, no grading, no score. Known were the tuning report, and a second count of the
  later calls, made as section 6's was (`student/plan/count_later_calls.py`, 2026-12-06T21:42:44Z: it parses the
  later calls' records in memory and prints counts alone, no text and no id): 179 calls and 154 distinct queries
  (96 of Haystack, 58 of Chronicle) in 34 and 16 sessions, 156 calls from main sessions and 23 from sub-agents,
  none equal to a query of the benchmark; the campaign's own calls are among them and leave the test (A4). A
  count of queries says nothing of any arm's score: the end was not chosen on an outcome. The estimate made with
  it, for independent queries and section 6's standard deviation of 21.4 points: ±2.7 points at 250 queries (the
  96 held out and the 154), ±2.3 at the 343 that the fixed end might have had; the verdict's interval resamples
  clusters and is expected to be wider than either (A11).
- **What does not change.** The rule's three conditions and their bounds; whose grades decide (12.8); the slices
  S2 and S2r with their seeds and sizes; the arms and the lists that the manifest holds; the removal of the
  campaign's calls and of equal texts; that the scan is made once, after the window's end; that the run is one.
  The benchmark's limit (2026-12-05T01:00:00Z) and the held-out queries are as they were.
- **In the code.** `final_prepare.WINDOW_END`, and nothing else of a command: the tests that pin the window's two
  instants and its width, and the tests whose clock stands a second before the end or at it, take the new instant;
  two texts name it (`student-env/README.md`, `student-env/stage3_jobs.py`). No guard is removed or loosened: the
  scan still refuses while the host's clock is before the window's end, which is now past, and `queries` still
  refuses a scan that was made for another end or began before this one.
- **What it costs, said beforehand.** With fewer queries the primary interval is expected to be wider than the
  fixed end would have given. If the
  conditions do not hold and the primary interval still reaches −1.0, the outcome is "not decided at this number
  of queries" (section 6), and its remedy would be more queries, which this decision gave up waiting for.
