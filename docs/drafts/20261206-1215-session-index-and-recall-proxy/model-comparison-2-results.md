# The second comparison of models, with and without `recall`: results

Protocol: `model-comparison-2-protocol.md` beside this file, committed before the first run (`6153f3f26`); scripts
`scripts/experiments/local-search/model-comparison-2/`. 396 runs on 6 and 7 December 2026, 23:55 to 00:05 UTC: a
pilot of 12 on the development half and 384 counted (48 questions, two arms, two subjects, twice). Every run
completed, none hit a bound, no instrument alarm. The stored runs are the Manure artifact
`9fd4c5e72a5d61d96bad3c952a82a291` (internal); `manure fetch <id> runs`, then `node report.mjs counted`.

**Arms.** A: the seven sources' own tools, no `recall`. B: the same and `recall`. One bundle (`25b5aab99`). From the
first request of each subject and arm, built twice before any run: arm B declares `blabber`, `context_recall`,
`historian_recall`, `mcp__haystack__get`, `mcp__haystack__retrieve`, `mcp__haystack__search`, `recall`,
`session_recall`, `tool_search`; arm A the same without `recall`; the system prompt, the history and every other
definition are the same bytes. Chronicle's and Manure's tools are deferred in both.

Each subject is read alone.

## The reading

| | claude-fable-5-2, medium | gpt-6.2-sol, medium |
|---|---|---|
| Right, A and B (of 96) | 96 and 96 | 95 and 94 |
| B minus A in points, 95% interval over questions | 0.0 [0.0, 0.0] | -1.0 [-3.1, 0.0] |
| A class that loses 20 points or more | none | none (P: -8.3 [-25.0, 0.0]) |
| Median calls a run on U, A against B | 4 against 2 | 6 against 2 |
| Median calls a run on M, A against B | 6.5 against 4 | 6.5 against 2.5 |
| Wrong on N, A and B (of 16) | 0 and 0 | 0 and 0 |
| **The reading** | **earns its place** | **earns its place** |

**Correctness is at the ceiling again and says "not less", not "more".** The only answers that are not right are
one subject's on one question (`p-2`, a paraphrase whose answer is in a Chronicle session): declined once of two
in arm A and twice of two in arm B. The reading rests on the calls.

## Correct / wrong / declined by class and arm

| Subject, arm | G (16) | U (28) | M (12) | P (12) | X (12) | N (16) |
|---|---|---|---|---|---|---|
| fable A | 16 / 0 / 0 | 28 / 0 / 0 | 12 / 0 / 0 | 12 / 0 / 0 | 12 / 0 / 0 | 0 / 0 / 16 |
| fable B | 16 / 0 / 0 | 28 / 0 / 0 | 12 / 0 / 0 | 12 / 0 / 0 | 12 / 0 / 0 | 0 / 0 / 16 |
| sol A | 16 / 0 / 0 | 28 / 0 / 0 | 12 / 0 / 0 | 11 / 0 / 1 | 12 / 0 / 0 | 0 / 0 / 16 |
| sol B | 16 / 0 / 0 | 28 / 0 / 0 | 12 / 0 / 0 | 10 / 0 / 2 | 12 / 0 / 0 | 0 / 0 / 16 |

The reader's coding (the three answers that are not right, and all 64 on N) differs from the mechanical one in no run.

## Calls and tokens

Median a run, A / B (tokens: input, cached and output together, as the provider reports them):

| | G | U | M | P | X | N | all |
|---|---|---|---|---|---|---|---|
| fable, calls | 2 / 2 | 4 / 2 | 6.5 / 4 | 13 / 2 | 6 / 3 | 20 / 14 | 6 / 2.5 |
| fable, tokens | 20 838 / 16 737 | 21 876 / 26 139 | 69 077 / 33 562 | 64 713 / 21 419 | 38 164 / 27 226 | 130 902 / 90 806 | 45 590 / 27 086 |
| sol, calls | 3 / 2 | 6 / 2 | 6.5 / 2.5 | 8.5 / 2 | 6 / 2 | 23.5 / 13 | 6 / 2 |
| sol, tokens | 23 204 / 14 415 | 31 553 / 18 593 | 47 668 / 19 326 | 32 489 / 18 624 | 27 635 / 21 218 | 124 868 / 77 949 | 32 538 / 19 552 |

B minus A of the mean a run, with the 95% interval over questions:

| | fable | sol |
|---|---|---|
| Calls, all | -4.0 [-5.4, -2.6] | -4.7 [-6.0, -3.6] |
| Calls by class: G | -0.1 [-0.8, 0.5] | -0.6 [-1.1, -0.2] |
| U | -2.9 [-5.0, -0.6] | -4.6 [-6.8, -2.8] |
| M | -3.2 [-5.8, -0.9] | -3.3 [-5.0, -1.3] |
| P | -9.2 [-13.5, -4.8] | -5.8 [-9.3, -1.6] |
| X | -5.1 [-8.8, -2.0] | -4.3 [-5.5, -3.3] |
| N | -5.8 [-9.9, -1.7] | -9.8 [-13.1, -6.6] |
| Tokens, all (mean A, mean B) | -20 012 [-32 618, -8 891] (63 996, 43 984) | -13 885 [-19 575, -8 382] (48 080, 34 195) |
| Output tokens | -290 [-425, -163] | -140 [-184, -99] |
| Seconds a run (mean A, mean B) | -2.3 [-3.6, -1.0] (11.5, 9.3) | -2.4 [-3.3, -1.5] (9.7, 7.4) |

Tokens by class, B minus A: fable G -4 008 [-12 327, 1 747], U -6 016 [-18 737, 9 068], M -21 084 [-41 081,
-1 701], P -37 179 [-65 313, -9 616], X -16 304 [-34 711, 3 778], N -49 608 [-107 240, -4 857]; sol G -6 945
[-11 608, -2 547], U -11 461 [-16 751, -6 794], M -17 485 [-28 755, -5 140], P -9 591 [-21 923, 10 636], X -3 777
[-8 710, 1 515], N -33 170 [-55 284, -9 792]. The intervals of a class rest on 6 to 14 questions and several
include zero; fable's median on U is higher in arm B though its mean is lower.

## The held-out half against the development half

| | fable, development | fable, held out | sol, development | sol, held out |
|---|---|---|---|---|
| Right, A and B (of 48) | 48 and 48 | 48 and 48 | 47 and 46 | 48 and 48 |
| Median calls, A / B | 5.5 / 3 | 7.5 / 2 | 6 / 2 | 6 / 2 |
| Calls, B minus A | -3.0 [-5.2, -1.0] | -5.0 [-7.0, -3.1] | -5.2 [-7.0, -3.6] | -4.3 [-6.1, -2.6] |
| Tokens, B minus A | -11 924 [-25 686, 2 247] | -28 099 [-49 208, -12 551] | -17 877 [-25 474, -11 159] | -9 893 [-18 370, -1 767] |

The difference in calls holds on the held-out half for both subjects; nothing was tuned on either half after the
pilot (the coordinator's decision, amendment 1).

## The class M in arm A: how a run got to the second source

Both subjects, 12 runs each, all right: the second source's own tool was called in 12 of 12; in the 8 runs whose
second source is deferred (Manure, Chronicle) `tool_search` was called in 8 of 8; the second source was called
more than once (a retry) in 8 of 12, with 30 (fable) and 32 (sol) calls of it in all. In arm B the same 8 runs
called `tool_search` in 4 (fable) and 2 (sol) and read the second source through `recall` in 4 and 6.

## What the runs say about decision 4 (arm B)

| | fable | sol |
|---|---|---|
| Runs that called `recall` (of 96) | 82 | 88 |
| of the 16 of G, where the question says where to look | 6 | 9 |
| First call of a run: `recall` / a source's own tool / `tool_search` | 74 / 22 / 0 | 88 / 7 / 1 |
| Searches of `recall`; reads through `recall` | 150; 40 | 155; 32 |
| Calls of the sources' own tools (arm A: 794 and 760) | 273 | 210 |
| of them outside N | 134 | 80 |
| Calls of `tool_search` (arm A: 70 and 131) | 18 | 39 |
| After a first answer of `recall` without a hit (4 and 7 runs) | searched with `recall` again 4 | again 6, `tool_search` 1 |
| Reads of a deferred tool: through `recall` / with the own tool | 40 / 0 | 32 / 7 |
| Reads of a direct tool: through `recall` / with the own tool | 0 / 66 | 0 / 61 |

The sources' own tools were still called in arm B, most on N (139 and 130 calls), where a model goes through the
sources one by one after `recall` found nothing, and for reading direct sources. Four reads through `recall`
(fable, two runs of one N question) came back "Not read": the model had raised the byte window of a Chronicle read
line beyond what Chronicle takes, as in the fifth canary.

## What the declaration costs

The definition of `recall` is 4 050 bytes (fable) and 4 034 (sol) of every request: the system prompt and tool
definitions are 16 447 bytes in arm A and about 20 490 in arm B, a quarter more. By a rule of four bytes a token
that is about a thousand tokens a request; the provider's count of it alone was not measured. **The runs earn it
back**: a run of arm B took 20 012 (fable) and 13 885 (sol) fewer tokens at the mean, with intervals wholly below
zero, because it made four to five fewer calls and therefore fewer requests. On G, where the question names the
source, the saving is smallest and fable's interval includes zero.

## Amendments

1. After the pilot, before the counted runs: the pilot's baseline was at the ceiling in M (6 of 6) and one answer
   short in P (3 of 4); the coordinator was told and decided to run as committed. Two counts were added to the
   report at the coordinator's request (medians side by side; the way to the second source in M).
2. After the runs: the reader's coding; the brief's file name and the task's size, which differ from the brief.

## What the comparison does not show

- A gain or a loss in correctness: 381 of 384 answers are right. Whether `recall` finds what the separate tools
  miss cannot be seen where they miss nothing.
- Real accounts: the fixture's sources are small (36 records, 26 sessions, 21 artifacts, 12 chat messages, 45
  session files), so one page of hits usually holds the answer; with larger sources the excerpt-then-read path
  and the cut at ten hits a source matter more than here.
- Blabber as deployed: the fixture's server searches by meaning, which the deployment may not; its content is
  reached by search only.
- A session that has loaded the deferred tools already, where arm A would save its `tool_search` calls.
- Other models and levels; each question was asked twice; a class's interval rests on 6 to 14 questions.
