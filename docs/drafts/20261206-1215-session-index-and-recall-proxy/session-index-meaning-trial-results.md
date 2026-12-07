# The session index's search by meaning on this host: what it costs and what it finds

Unit X5 (`unit-x5-search-by-meaning.md`, points 8 and 9). Measured on 6 and 7 December 2026 on this host's own
session files (128 processors, load 40 to 60 while the worker embedded), with the extension's own worker at its
lowest priority and the host's local embedding service, which the account's search settings name. A private
index under `$XDG_RUNTIME_DIR`, removed afterwards; numbers only. The index held the conversation only
(`conversation-only`), so `words` was asked of the same text as `hybrid`.

- Scripts: `scripts/experiments/session-index/meaning-trial.mjs` (the whole build and both measurements),
  `meaning-rest.mjs` (a worker on the embedded index: start, rest, stop, second start), `meaning-step-budget.mjs`
  (the worker's loop with a step's time given; a question's time).
- Outputs: `session-index-meaning-trial-output.txt`, `session-index-meaning-rest-output.txt`.
- Versions: the build and the measurement against `words` ran on the extension at `051385100` and the engine at
  `aed09f1bd` (before its final form); rest, restart, stop and a question's time of 50 ran on `0abe95eb3`, the
  engine with its repair E3 (`594f2147d`). What a question ranks did not change between the two.

## 1. What it costs

| What | Measured |
|---|---|
| Session files; conversation parts; chunks | 13,448; 128,986; 345,130 when the embedding ended (346,046 an hour later) |
| The first look (the conversation indexed, no vector yet) | 937 s; index 502 MB; worker's peak resident memory 429 MB |
| To embed | 344,394 chunks in 3,223 s (54 min): 107 chunks a second |
| The vectors on disk (768 dimensions, 2-byte floats) | 730 MB more in the conversation index (1,232 MB with them) |
| The saved graph | 626 MB, one file |
| The worker's resident memory while it embeds | median 720 MB; it grows with the graph, 1,039 MB at the end |
| The worker's resident memory at rest | 960 to 1,010 MB: it holds the whole graph while it holds the lease |
| The worker's processor while it embedded | about 1,370 s over the 3,223 s (1,065 s for the first look before it) |
| A start on a saved graph of this engine | "complete" recorded 11.8 s after the start; processor 6.2 s |
| A start that must build the graph again | 184,000 of 346,000 vectors taken in in 545 s, a step a look; processor 428 s |
| At rest, the host's sessions being written | 10.5 % and 18.1 % of one processor over 181 s each (below) |
| A stop | 3.3 s and 3.8 s, the save of the graph in it |
| A question in `hybrid`, scope project, 50 | median 532 ms, longest 1,811 ms |
| A question in `hybrid`, scope all, 50 | median 621 ms, longest 852 ms |
| A question in `words`, scope project and all, 50 each | median 321 and 428 ms, longest 557 and 632 ms |
| The process that hosts the worker | event loop late by 1.1 ms at the median, 1.2 ms at the 99th percentile |

- The rate is the service's and the host's: the proposal reckoned with 145 chunks a second (39 minutes), and
  the first minutes of the run had that rate; over the whole run it was 107.
- **At rest.** Once the embedding is complete the worker makes no step until text is put or removed: in the
  second rest its word in the lease was `waiting` at 173 of 180 looks and `embedding` at 7, and the embedding
  went from complete to not complete once (a live session was written); in the first rest it went so 7 times.
  From the two, a look over the 13,448 unchanged session files costs about half a second of a processor every
  five seconds, and each time text was put its embedding cost about 2.3 s more (the step, the engine's read of
  what lacks a vector, and the count that proves "complete").
- A question's time is that of its whole process (start of Node, the catalogue, the index, the graph mapped, one
  request to the service, the ranking, the excerpts). In the first run, with 22 questions a line and the worker
  busy beside them, the medians were 653 and 730 ms (`hybrid`) and 379 and 478 ms (`words`). None of the 144
  questions in `hybrid` was refused or ended at the bound of 4 s.
- The host's event loop: its longest delays (1.1 s) were this trial's own readings of the state inside the
  hosting process, which a session does not make there.

## 2. What it finds, against `words`

Targets that need no reading of a session by anyone. *Names*: the query is a session's name, which is not
indexed, and the target is that session. *Quotes*: eight consecutive words of a conversation part drawn evenly
from all parts, and the target is its session. For each: whether the target is among the first 3 and the first
10 sessions of the first page, with the Wilson interval at 95 %, and the difference over the same questions
with its interval. Each question had the time the tool gives it; none was refused in either mode.

**The host has 44 sessions with a name, not the 200 the brief hoped for.** All 44 were taken; the second half of
a fixed random order (seed 20261206) was held out. Nothing was tuned on the other half.

| Task | Scope | First | `words` | `hybrid` | `hybrid` less `words`, points |
|---|---|---:|---|---|---|
| Names, held out (n = 22) | all | 3 | 36.4 % (19.7 to 57.0) | 63.6 % (43.0 to 80.3) | +27.3 (8.7 to 45.9) |
| | all | 10 | 59.1 % (38.7 to 76.7) | 81.8 % (61.5 to 92.7) | +22.7 (5.2 to 40.2) |
| | project | 3 | 45.5 % (26.9 to 65.3) | 68.2 % (47.3 to 83.6) | +22.7 (5.2 to 40.2) |
| | project | 10 | 59.1 % (38.7 to 76.7) | 86.4 % (66.7 to 95.3) | +27.3 (8.7 to 45.9) |
| Names, not held out (n = 22) | all | 3 | 13.6 % (4.7 to 33.3) | 27.3 % (13.2 to 48.2) | +13.6 (-0.7 to 28.0) |
| | all | 10 | 18.2 % (7.3 to 38.5) | 45.5 % (26.9 to 65.3) | +27.3 (8.7 to 45.9) |
| | project | 3 | 22.7 % (10.1 to 43.4) | 40.9 % (23.3 to 61.3) | +18.2 (-2.3 to 38.6) |
| | project | 10 | 31.8 % (16.4 to 52.7) | 68.2 % (47.3 to 83.6) | +36.4 (16.3 to 56.5) |
| Quotes (n = 200) | all | 3 | 96.0 % (92.3 to 98.0) | 91.0 % (86.2 to 94.2) | -5.0 (-8.0 to -2.0) |
| | all | 10 | 97.0 % (93.6 to 98.6) | 96.5 % (93.0 to 98.3) | -0.5 (-1.5 to 0.5) |
| | project | 3 | 97.0 % (93.6 to 98.6) | 92.5 % (88.0 to 95.4) | -4.5 (-7.4 to -1.6) |
| | project | 10 | 97.5 % (94.3 to 98.9) | 97.5 % (94.3 to 98.9) | 0.0 (-1.4 to 1.4) |

**The reading, as the brief fixed it.** "Hybrid finds what words misses" holds: on the held-out names its share
among the first 10 is higher by 22.7 points under scope all and 27.3 under scope project, and both intervals
of the difference are above zero; on quotes it is lower among the first 10 by 0.5 points and by none, within
the 2 points allowed.

What the figures also say, and the tool's words follow:
- The names are few: 22 held out. The intervals are wide, and the two halves differ much in what `words` finds
  (59 % and 18 % among the first 10), which is the chance of a small sample. Over all 44, under scope all,
  `words` has the target among the first 10 for 17 and `hybrid` for 28; no name was found by `words` alone.
- A session that a quote names is placed lower by `hybrid`: among the first 3 it stands 5.0 and 4.5 points less
  often than by `words`, with intervals below zero. Among the first 10 the two are level. So for words that are
  known to stand in a session, `words` is the better mode, and the declaration says so.
- A name is a few words about a session, not a question in a sentence. That a sentence is ranked as well was
  not measured here; the engine's own measurement of questions in sentences is in its README.

## 3. What the run found besides

- **A stall, and its repair.** The worker of the first run embedded all but some 280 chunks and then made step
  after step, at a whole processor, without an end: its steps had 250 ms, and once few chunks lack a vector the
  engine's read of them takes longer than that, after which a step planned nothing and said that there was
  more. The run was let go on to its measurements by writing "complete" into its own private catalogue by hand;
  line "2." of the output therefore counts 329 s of the stall, and its "at rest" is the stall. Three things
  changed: the engine deals with at least one chunk of a page it has read and gives the graph its turn in every
  step (unit E3); the worker's step has 5 s; and a step that embeds nothing and says that there is more is
  followed by a wait until the next look, so that such a defect costs a step a look and never a processor.
- **The repair at this size.** With the step's old 250 ms on the engine with E3, on the index of 346,046 chunks:
  the worker put what had been appended, embedded it, took it into the graph, recorded "complete" after 4 steps
  and 10.4 s, and saved the graph at its stop (generation 110, no vector newer than it); 7.5 s of a processor,
  the look at the session files and the save in it.
- **The chunks that seemed impossible to embed** in the first run were only the ones the stall never reached:
  after the repair every chunk had a vector, and the worker's count of what cannot be embedded was 0.

## 4. Not measured

- The whole build was not run again on the final engine: the time to embed, the sizes and the memory are of the
  engine at `aed09f1bd`.
- A question while the graph's file lags far behind (more than 4,096 vectors newer than it), and a question
  under a scope of one session of very many passages.
- The mode in the hands of a model: the canary of two models follows this unit.
