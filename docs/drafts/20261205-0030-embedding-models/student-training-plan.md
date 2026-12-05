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
| Reserve | 87 families give no training session: 1,532 sessions of the corpus are of families the student saw no text of |
| Final test | 96 scored held-out queries and every query after 2026-12-05T01:00Z: about 190 two days later, ±3.0 points |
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
  again just before and after the export and removes a session whose last timestamp is not before the cut in either.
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
  text predates its earliest query. For the selection it is a weakness: a sub-agent can hold what a search returned.

**The reserve [D].** The brief asks for results "separately for queries whose graded sessions are of families with
and without training sessions, if the counts allow". **Without a reserve they do not** (254 sessions, 6 %). So a
third of the families gives no training session: the corpus's 260 families are ordered by their number of corpus
sessions, descending (ties by id), and those at positions 1, 4, 7, … (from 0) are reserved: 87 families, 65 of
which would have given 1,803 sessions (`student/plan/holdout_counts.py`).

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
of the positive's family as a negative (adjacent pieces and a root's copy of a sub-agent's text are not wrong
answers). A text that occurs in more than one family (119 of the hundred's 32,128 distinct texts) is a group of
its own and no query is written from it; otherwise the builder would join whole families. A passage enters the
builder's pool as a further "returned passage" (rank 2 and up, never the positive) of a query of its own family.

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
  the comparison is of the stored ids (a hash of service and text), so no held-out text is read.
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
  it has it for families it saw no text of. It cannot confirm a gain on real queries: a gain on S can be the
  student having learnt the writer. The claim rests on the primary measure.
- **The judge is the writer's model.** An arm trained with L has learnt which passage that model takes to fit a
  query, and the same model grades its results; K has no such dependence. The report gives both side by side (10.8).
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
2048`, `--positive-k 1`, and 2,000 written queries kept out of training for the trainer's agreement report.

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
- Six runs side by side on six GPUs. No arm is added after results are seen, but by the coordinator's word (reported).

## 5. Selection, on the tuning split only

- **Scoring.** Each of the six checkpoints (its `model/`, loaded as the benchmark loaded `student`) is a model of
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
- The same checkpoint's 128 is reported with the same three conditions, not chosen separately. The choice is
  written down (recipe, weights' SHA-256, the figures) before the final test. The tuning figures of a trained arm
  are for choosing only: a tuning query was asked before part of the training text was written, and its family's
  sub-agents may be trained on (3.2). The final test has neither.

## 6. The final test, scored once, by the coordinator's word, after the choice is recorded

- **Queries.** The benchmark's held-out queries (24 of Chronicle, 74 of Haystack; 22 and 74 have at least 20
  candidates today) **and** every query of a search call made from 2026-12-05T01:00:00Z until a new scan of the
  transcripts that precedes the scoring (the benchmark's definitions; the scan writes to a directory of its own,
  so the benchmark's split is not drawn again). Dropped: a text that equals a tuning query or a written training
  query; a query asked in a session of this unit, which asks none. Candidates by the benchmark's time and family
  rule with the new scan's times, over the same export of the corpus.
- **How many, how wide.** Counted without reading them **[R]** (`student/plan/count_later_calls.py`, 13:30Z): 25
  calls and 25 distinct queries in the first 12.5 hours (6 of Chronicle, 19 of Haystack; 8 from sub-agents; none
  equals a query of the benchmark), about 48 a day. The paired difference of `student-256` to `eg2-768` has a
  standard deviation of 21.4 points over the 216 tuning queries (`student/plan/interval_widths.py`): **the 96
  held-out queries alone give ±4.3 points**, too wide to decide on unless the difference is above +2.3; about 190
  queries two days after the limit give ±3.0; 440 would give ±2.0.
- **Slices**: R′ (Chronicle's queries), T′ (Haystack's on the corpus), H′ (Haystack's on its records), and **S2**,
  a new synthetic slice: 3,000 pieces **[D]** (the benchmark drew 1,500) by seed 20261207 from the corpus's pieces
  of 400 bytes or more without those drawn for S, with slice S's prompt and sampling: about 2,400 queries, ±1.6.
- **Arms**: stock at 768 (the baseline) and 256; the chosen checkpoint at 768, 256 and 128; the October student at
  256; the index over the 256 prefix of stock 768 (`eg2-256>768`); the teacher at full width; the random control.
  The harness ranks every width of a model; the pool holds every list it wrote and the tables give them all.
- **The rule**: the same three conditions on these queries (primary R′+T′, confirming S2, guard H′), read for the
  chosen checkpoint at 256 and reported for it at 128. **The reserved run** of the same queries (candidates in the
  reserved corpus) with **S2r**, 3,000 pieces drawn from the reserved corpus alone: the same figures, beside them.
- **Reported whatever the outcome**: every arm's figures with intervals in both runs; R′ and T′ apart; the
  held-out queries and the later ones apart; the counts of queries scored and left out (fewer than 20 candidates,
  an ungraded pair, nothing relevant in the pool: likelier for the later queries, whose subject may be newer than
  the export); the benchmark's controls; and, counted afterwards, the training passages that hold a query's text.
- **Once**: the script that lays out the run `final` refuses without the recorded choice and when the run exists.
- **What "passes" means.** At 256: on queries asked after everything the student was trained on, its 256-dimension
  vectors are within the rule's bounds of the stock model's 768 on the real queries, on fresh paraphrases and on
  Haystack's records; the benchmark then holds nothing against storing 256 with this student, and the reserved run
  says whether that also holds for families it saw no text of. At 128: the same for its first 128 coordinates.
- **If the interval is too wide** (the conditions do not hold and the primary interval still reaches −1.0): the
  unit reports "not decided at this number of queries", with the difference, the interval and the number of
  queries that would give ±2.0: an outcome, not a failure. A loss is "shown" only if the interval lies below −1.0.

## 7. Controls of the training itself

1. **Inputs.** On a seeded 20,000 rows of the real corpus file: N's `tokcache.py verify`, and the cached ids
   against the harness's tokenization, as in the toy (none of 6,377 differed). A difference stops the run.
2. **A run that changes nothing reproduces the October figures**, before the six runs start. 20 steps at learning
   rate 0 over the real data, saved by the trainer: its tensors must equal the start's bit for bit (toy: 413 of
   413); and its directory, embedded in the benchmark's six shards and ranked as a model of the harness, must give
   the benchmark's `student` arms again: the same top lists for at least 99 % of the tuning queries of each slice
   at each width (two embeddings need not agree to the bit **[I]**), and R+T nDCG@10, S recall@10 and H nDCG@10
   within 0.1 point. Else the trainer's loading, prompts or saving differ from the harness's: stop.
3. **Each run**: finite losses; the trainer's agreement report on the 2,000 written queries kept out of training
   and their passages (the teacher's ten nearest among the student's, at each width).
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
- **Checkpoints and every derived file** under `student/` (`train/<arm>-s<seed>/`); about 100 GB in all.

## 10. Open, for the coordinator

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
  held-out queries and the queries after the limit were not read, embedded, ranked or graded**; they were counted.
  N was not changed: no branch, no work tree, no file. This unit made no search call of the two services.
