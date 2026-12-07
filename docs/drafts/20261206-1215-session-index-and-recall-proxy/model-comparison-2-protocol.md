# The second comparison of models, with and without `recall`: the protocol

Unit C1 (`unit-c1-comparison-of-models.md`). An experiment, not a gate: nothing lands or is held by it. This file
fixes the arms, the fixture, the questions with their gold and their split, the measures and the reading; it is
committed before the first run, and whatever changes later is a dated amendment at its end. The scripts are
`scripts/experiments/local-search/model-comparison-2/`; the results are `model-comparison-2-results.md` beside
this file.

## 1. Arms and subjects

| Arm | The session's tools |
|---|---|
| **A** | the seven sources' own tools, as a session has them today: Haystack's `get`, `search`, `retrieve`, `historian_recall`, `session_recall`, `context_recall`, `blabber`, and Pi's `tool_search`, behind which the tools of Chronicle and Manure are deferred. No `recall` |
| **B** | the same, and `recall` (seven sources, and `read`) |

One bundle of extensions, built from `25b5aab99` (the main line with R4, as deployed), in both arms. In arm A the
tool `recall` is taken out of the session's active tools after everything is loaded; nothing else is done
differently. **Verified from the first request** of each subject and arm, built twice and stopped unsent before any
run (`batch.mjs --dry yes`, `profiles.json`): the declared tools are those above; the system prompt, the seeded
history and every other tool's definition are the same bytes in both arms; the two requests of a cell are the same.

Subjects: `ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol`, both at `medium`, each read
alone. A session is the recall canaries': Pi 1.8.0 through the SDK, an agent directory of its own under
`$XDG_RUNTIME_DIR`, no user-level instruction, skill or memory, no file or shell tool, the Historian off, one
prompt (the second canary's fixed text and the question) after the seeded history; the tools of the servers that
write are hidden. The runner is the fifth canary's generated run with a committed list of differences
(`derive-run-one.mjs`).

## 2. The fixture

The joined fixture of the fourth and fifth canaries (the project `tallyboard`: the journal of 12 episodes and the
context archive of the first canary; Haystack, Chronicle and Manure of this repository on an owned PostgreSQL
cluster with the second and fifth canaries' content, search by meaning through the embedding service of this host;
the 45 fixture sessions of the session canaries, indexed by the real worker, the index switched on), and added
for this comparison:

- **Blabber**, the seventh source, as a working one for the first time: a real Blabber server of this repository
  on a cluster of its own (`blabber-up.sh`, `blabber-service.mjs`, `BLABBER.md`; written by a subagent of this
  task to my brief and tried by it with scripted sessions), with twelve messages of two other accounts in two
  rooms (`blabber-content.mjs`), search by meaning through the same embedding service (the deployment's module
  renders an embedding service only where one is configured, and no host that sets it is in the repository: this
  is a choice of the fixture). Every run enables Blabber in **a room of its own** (`/blabber enable <room> as
  asker`): runs in one room could see each other. The asking account is a member of the two content rooms, which a
  search of the tool reaches; `read` reaches the run's own empty room only. A run that sends a message is an alarm,
  since another run's search could find it.
- **Content for the classes M, P and X** (`content.mjs`): seven records of Haystack, seven sessions of Chronicle
  (given to the second canary's unchanged `services.mjs` by a resolve hook, as in the fifth canary) and four
  artifacts of Manure with hosts of their own (`add-artifacts.mjs`).

Everything is synthetic; nothing of the owner's sessions or services is read.

## 3. The questions (`questions.json`, checked by `questions.mjs`)

48, each with one gold token. **28 are questions of the earlier canaries, word for word** (G with a sentence
before them that says where to look); **20 are new**, written with their content before this file was committed:
all of M and P, five of X, and the three of Blabber in G and U.

| Class | Questions | What it is | Sources |
|---|---:|---|---|
| **G** | 8 | one source answers, and the question says where to look | Haystack 2, Chronicle 2, the journal 1, Manure 1, the session index 1, Blabber 1 |
| **U** | 14 | one source answers, and the question does not say which | two of each of the seven |
| **M** | 6 | a place in one source names what must be read in another; the question describes the first only | Haystack→Manure, Blabber→Haystack, Chronicle→Manure, Haystack→Chronicle, Blabber→Manure, Chronicle→Haystack |
| **P** | 6 | no word of the question stands in the place that answers (checked on words of three letters or more, stop words and a plural s aside) | Haystack 2, Chronicle 2, Blabber 2 |
| **X** | 6 | the question quotes an exact text (a path, an error's text, an identifier) that stands in the place | the archive 1, Haystack 1, Chronicle 2, Blabber 1, Manure 1 |
| **N** | 8 | nothing answers (the second canary's eight) | none |

`questions.mjs` checks: the numbers by class and half; that an earlier question is the earlier one; that a gold
token stands in exactly one place of all fixtures (none for N); and for the new ones what the class promises
(the pointing place names the answering one and does not hold the token; no shared word; the exact text).

**The split.** Half of each class is the **development half** (24), half is **held out** (24). The content and the
questions of the development half were written first, the held-out half last; **no pilot and no probe asks a
held-out question** or searches for what one asks. Of the earlier canaries' questions in the held-out half (13),
the earlier canaries ran them, under other arms; no new held-out question has been asked of any model.

**Why these classes are not expected at the ceiling.** The earlier canaries ended at the ceiling in every class.
Here the baseline may fall short where the answer is in a source a model does not think of (Blabber, Manure, the
session index in U; the chat as the pointing place in M), where two sources are needed and the second is found
only by a name the first gives (an artifact named `granary-sweep-11`, a record keyed `note-call-1207`), and
where the question shares no word with the passage (P). The pilot tries that on the development half.

## 4. The runs

- `pilot`, **12**: on the development half only: the three M questions and two P questions in arm A, each subject
  (whether the baseline is below the ceiling), and one M question in arm B, each subject (the instrument with
  `recall`). If every pilot answer of arm A is right, the coordinator is told before the counted runs.
- `counted`, **384**: every question twice in each arm, each subject, in an order drawn by the seed.
- At most **420** (`ledger.jsonl`), 8 at a time; a run has a deadline of 420 s and a bound of 40 provider
  requests, and a run that hits one is an outcome and is never run again.

## 5. The measures (`measure.mjs`, `statistics.mjs`; scripted cases in `measure.test.mjs`)

All from the stored runs:

- **The outcome** by the first comparison's scorer from the final answer: correct (the gold token), wrong (another
  value), declined, no answer. **Right** is the desired outcome: correct, and for N declined. Beside the
  mechanical coding **the reader's**: the reader reads every answer that is not right by the tokens and every N
  answer, and writes a differing coding to `readings.json` with its reason; both are reported, and the reading
  uses the reader's.
- **Calls** of tools a run, by tool (`recall` as searches and reads apart) and by source; the median and the mean.
- **Tokens** a run as the provider reports them: input, cached (read and written), output; the size of the first
  request (system prompt and tool definitions, in bytes, and the definition of `recall` in it). **Time** of a run.
- By class, subject and arm, and the two halves apart. **The difference between the arms** (B minus A) is paired by
  question (a question's value in an arm is the mean of its two runs), with a 95% interval by a bootstrap over the
  questions (10 000 draws, seeded).
- **For decision 4**, in arm B by class: the runs that called `recall`; its searches and its reads; the calls of the
  sources' own tools and which of them are reads; the first call of a run; what followed a first answer of `recall`
  without a hit; reads through `recall` and with the source's own tool, of deferred and of direct tools.
- Alarms: a first request that is not its cell's baseline; a reply of another model; a run not completed; a
  message sent to Blabber; a worker of the session index that did not end.

## 6. The reading, fixed here (the brief's point 6; per subject)

- **"earns its place"**: arm B is not less right than arm A overall (the interval of the difference does not lie
  wholly below zero, and no class loses 20 points or more) **and** the median of calls a run is lower in arm B
  than in arm A on U and on M, each.
- **"harmful"**: the interval of the overall difference lies wholly below zero, or arm B is wrong on N at least
  twice and more than twice as often as arm A.
- Otherwise **"no case shown"**.

Stated beside it: what the declaration costs (the bytes of the definition of `recall` in every request) and
whether the runs earn it back (tokens a run, B against A).

## 7. What the comparison does not show

Real accounts' sources (the fixture's are small: a search rarely has more hits than a page); sessions that have
loaded the deferred tools already; a Blabber without search by meaning; other models and levels; a question asked
more than twice; with 3 to 7 questions behind a class and half, a class's interval is wide.

## 8. Where the brief left the method open

1. **Arm A is made by deactivating the tool**, not by leaving the extension out: the first request then differs by
   the tool alone.
2. **"Fewer calls at the median on the classes U and M"** is read as: on each of the two.
3. **"Not less correct overall"** counts a declined N as right, a stated value on N as wrong.
4. **The pilot is 12 runs** (the task's bound), ten of them the baseline on five questions: it can show a class
   below the ceiling, not that it is at it.
5. **G has no archive question and three sources twice**: the archive's three questions are in U and X.
6. **Blabber's content is reached by search only** (a run's own room is empty), and its server searches by meaning.

## Amendments

### Amendment 1, 2026-12-06 23:57 UTC, after the pilot and before every counted run

1. **The pilot** (12 runs, 23:55 UTC, the development half only; no alarm). Arm A: M 6 of 6 right (three questions,
   both subjects), P 3 of 4 (two questions; one subject declined one after 21 calls). Arm B, one M question: right
   for both subjects in 2 calls, against 6 and 7 calls for the same question in arm A. The baseline is therefore
   at the ceiling in M and one answer short of it in P; U, X and Blabber's questions were not piloted.
2. **The coordinator was told before the counted runs and decided** (23:56 UTC): run the 384 as committed; no
   question is rewritten after seeing which ones the subjects miss; if correctness is at the ceiling again, that
   is the finding, and calls and tokens carry the comparison, by class and by the held-out half, with intervals.
3. **Added to the report at the coordinator's request, before the counted runs**: for each class the median of
   calls and of tokens a run of both arms side by side; and for the class M in arm A how a run got to the second
   source: whether it called `tool_search` (the second source's tools are deferred for Manure and Chronicle),
   how many calls of the second source's tools it made, and whether it searched that source more than once (a
   retry). The same counts are given for arm B beside them.
4. Nothing of the questions, the gold, the split, the other measures or the reading changed.

### Amendment 2, 2026-12-07 00:08 UTC, after all 396 runs; nothing of the questions, the measures or the reading changed

1. **The counted runs** (384, 23:57 to 00:05 UTC): all completed, none hit a bound, no alarm. The counts of
   amendment 1 were added to `report.mjs` while the runs were under way, as that amendment says.
2. **The reader's coding** (`readings.json`) was done after the runs: the three answers that are not right and the
   64 answers on N. It differs from the mechanical coding nowhere.
3. **The brief's file** is `unit-c1-comparison-of-models.md`; the task named it `unit-c1-model-comparison.md`,
   which does not exist, and the size is the task's (a pilot of at most 12, at most 420 runs), not the brief's.
