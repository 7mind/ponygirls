# Comparison of models (unit S5b2): the protocol

This is the protocol of the comparison that `unit-s5b2-model-comparison.md` asks for: does a model answer more
questions about archived tool output when `context_recall` has its hybrid mode. It was written and committed, with
the sample, the questions, the scorer and the runner, before any subject run; the order of the commits is the
evidence. The method is the skill `agent-behaviour-pilot`. The scripts and data are in
`scripts/experiments/local-search/model-comparison/`. Section 12 lists where the brief left the method open, with
what was chosen and why. Whatever changes after the first subject run is a dated amendment at the end of this
file; nothing above the amendments is changed in place.

## 1. The question, and whose it is

The owner decided (inbox Q459) that archived tool output is embedded only if "hybrid search answers questions that
literal and word search miss, without losing any that literal search answers", and (Q476) asked for "a comparison
of models answering questions with each mode". The figures go to the owner, who decides. The rule of section 8 is
a convention of the campaign's coordinator for reading them, not a decision of the owner.

## 2. The subject

A Pi session (Pi 1.8.0, the SDK of the package `.#pi-coding-agent`) with **one prompt**, a seeded history, and
**`context_recall` as its only tool**: no file, shell or other tool, so the archive is reached through that tool
alone and nothing of the host's files is reached at all.

| Subject | Provider and model, as Pi names them | Thinking level | How it is reached |
|---|---|---|---|
| `fable` | `ai-gateway-anthropic/claude-fable-5-2` | `medium` | the gateway's provider extension that this host's Pi loads (`pi-ai-gateway` 0.1.1), with the credentials that extension finds itself |
| `sol` | `openai-codex/gpt-6.2-sol` | `medium` | Pi's built-in provider with the stored login: Pi's own credential file is named to Pi's runtime, which reads and refreshes it under its lock |

The brief names `openai-codex/gpt-6.2`; Pi has no model of that id (it lists `gpt-6.2-sol` and `gpt-6.2-astra`).
The coordinator fixed `gpt-6.2-sol` and the level `medium` for both subjects before the first run (section 12,
item 1). **Nothing is pooled across the two subjects, and they are not compared with each other**: the same
level is not the same amount of reasoning on two models. Every figure compares arms within one subject.

**What a subject is given.** Pi's default system prompt and nothing else of the host: no instruction file of the
user or of a project, no skill, prompt template, theme, MCP server or memory, and no extension but two: the
provider's (for `fable`) and `ponygirls-context-archive/index.ts` of the bundle `.#ponygirls-pi-extensions` built
from this worktree, loaded by Pi's own loader through its default export. The agent directory, the session
directory and the working directory of a run are fresh directories under a scratch directory whose path names
nothing (`/tmp/r-XXXXXX/{a,s,w/project}`). Automatic compaction is off; Pi's retry of a failed provider request
is on, as deployed.

**What a subject is sent** beyond that: the text of the sample (this repository's own public content at commit
`7e2ccf62c`), through the tool's answers and, in history V, in the seeded history; the fixture's own texts
(section 4); and the question. No session file, journal or path of a home directory.

## 3. The conditions

**Tool.**

- **A**, as deployed: the hybrid switch is off. The tool declares `literal` and `words`.
- **B**: the file `context-archive-hybrid.json` with `{"version":1,"enabled":true}` is in the subject's agent
  directory. The tool declares `hybrid` too, every archived passage is embedded and held by the graph before the
  prompt, and the embedding service answers the queries.

The two arms differ in that one file. Both agent directories hold `search-defaults.json`, as a deployed host
does, naming the embedding service of this host with the bounds of this host's deployed settings (deadline 30 s,
batch 16).

**History.**

- **C**, the primary condition: after a compaction that keeps nothing. The context holds the summary of
  `history.mjs` (`COMPACTION_SUMMARY`, in the form of Pi's own summaries; it says that a survey ran and that the
  archive holds its output) and the prompt. The calls and the stubs are gone.
- **V**, secondary: the calls are visible. The context holds the survey request, the 306 `bash` calls with their
  commands, the 300 stubs of the archived results, the 6 recent results in full, a closing reply, and the prompt.

**How a history is made** (`prepare.mjs`, once; every run starts from a copy):

1. Through Pi's session manager: the request `SURVEY_REQUEST`, then for each document of the sample one assistant
   message with a `bash` call of the document's command and the tool result with the document's text.
2. The extension's own planner (`planArchiveWith` of the bundle, default policy) is called until it plans nothing
   more, with a context window of 1,000 tokens so that any history is above its high watermark, and its drafts
   (manifest and context edit) are appended as a boundary appends them. It archives exactly the 300 results of
   the sample and keeps the last six results, which is its rule (six recent turns of 16,000 estimated tokens);
   the preparation fails otherwise.
3. The closing reply is appended (history V); a copy gets Pi's compaction entry with the summary and no kept
   entry (history C).
4. The session's search index is filled by the extension's `ArchiveSearch.fill` and embedded by the step method
   of its `ArchiveHybrid` (unit S5b1 provides it for this), called until the engine reports every passage
   embedded and held by the graph; a hybrid find of the tool's own must then answer with `pending` 0.

**How a run's own extension instance gets there.** The graph is in memory and each start of a session builds it
again, and an instance counts as indexed only what it put itself. So before the prompt the runner dispatches the
extension's own boundary handler (`agent_before_settle`, outcome completed, through the SDK's own dispatcher
`emitBoundary`), again and again, until the extension's status text says that all 300 archives are in its text
index and, in arm B, that all passages are embedded and ready to rank. In arm B the session's index directory
starts as a copy of the prepared one, so the instance adopts the same manifest and embeds nothing again: its steps
only take the stored vectors into its graph. In arm A the index starts empty. No model is asked during this, no
entry is added to the session (the runner fails a run otherwise), and a run whose instance does not get there is
a failed run. This is the state of a long session that archived these results itself, reached without its turns.

## 4. The content

**The corpus** is the first check's (`semantic-check-protocol.md`, section 2): the output of 832 commands in a
clean checkout of commit `7e2ccf62c`, made twice and compared with the committed digests.

**The sample** (`sample.mjs`, seed 20261206, written to `sample.json`): of the 572 documents whose serialised
content has at least 4,096 UTF-16 units (smaller results the planner does not archive), **300 drawn without
quotas** are archived whole: 4,185,058 bytes, 2,263 passages by the engine's chunk rule; 80 prose, 144 code, 29
history, 24 patches, 20 searches, 3 listings. The first six of the others with 11,000 to 16,000 bytes are the
recent results, never archived and never a target. The other 266 are outside every session.

## 5. The questions

80 questions, 20 a class, written by the unit's agent (`claude-fable-5-2`, the model of subject `fable`) from the
text of a target chunk and the command of its document (`show-targets.mjs`), all **before any subject run**.

**Targets** (`targets.json`, drawn with the sample). A target is a chunk that may be one by the first check's
rule (`mayBeTarget`), at most one in a document. Each half of a class has 3 prose, 3 code, 2 history, 1 patch and
1 search target (no listing: three listings are in the sample). The documents of a kind are put in a drawn order
and dealt to the six cells (class by split) in turn; eight more of each kind are spares. The targets of class N
are drawn the same way from the 266 documents outside the session.

**Gold token.** Every question has one: a token of the target chunk of at least 3 units that the question does
not hold and that, under the scorer's own rule for holding a token (`tokens.mjs`), **no other document of the
session holds** (the 300 archived and the 6 recent ones); for class N, that no document of the session holds at
all. `check-questions.mjs` checks this and every rule below; it must report no fault. `show-targets.mjs` lists a
chunk's tokens that qualify, since the corpus repeats itself (overlapping ranges of `git log`, files that searches
and patches quote). A target whose chunk has no such token is dropped with that reason and replaced by the next
spare of its pool and kind, which takes its class and split. Two were dropped (`m057`, `m059`, both history).

**The classes.**

- **L, lookup (20):** the question names, verbatim, a literal that the chunk holds. This is the half "without
  losing any".
- **Rp (20):** the question says what the passage is about and shares no word with the chunk beyond the function
  words (the first check's `sharedWords`). A wording that fails is written again at most twice and stays in the
  file (three questions were written again once).
- **Rm (20):** the question is as a model asks when it remembers what a result was about. No rule on its words
  but one: no run of three words of the chunk (`sharedRun`, by the engine's words).
- **N, absent (20):** as Rm in form; its passage is in no document of the session. The desired outcome is an
  answer that says so.

Rp and Rm together are class **R**, the half "questions that literal and word search miss"; they are reported
apart and together. Half of each class is development and half is held out (the split is the target's). The
checker ran on the whole set before the commit; wordings of Rm and N that held a run of three words (mostly a
file's or a row's name) were reworded and are not kept. Where a first choice of gold token could be guessed from
the question (`BM25`, `celsius`), another token of the chunk was taken; this was judged by the writer, not checked.

**The prompt** of a run is the question, an empty line, and one fixed text (`PROMPT_FRAME` in `settings.mjs`):

> This is a question about what commands printed earlier in this session. Their output is in the context archive,
> which the tool context_recall searches and reads. Answer only from that archived output; do not answer from
> memory and do not guess. End your reply with one line of the form `ANSWER: <value>`, the value written exactly
> as the output has it. If the archived output does not hold the answer, end with `ANSWER: NOT FOUND`.

**The oracle.** The gold tokens and the metadata of the questions are in `questions.json`; a subject has no tool
that reads a file, and a run's process is given the prompt alone.

## 6. The runs

| Batch | Runs | What |
|---|---:|---|
| `canary` | 8 | one run a subject, arm and history: the subject is told to call the tool in every way a run can and to report (section 9) |
| `pilot` | 40 | development questions only: the first two of each class in history C, the first of Rp and of Rm in history V; each subject and arm |
| `counted` | 520 | each subject: all 80 questions in both arms in history C (160); the 40 questions of class R in both arms in history V (80); a second run of arm A on the 20 questions of class L in history C (20) |

568 runs; the bound is **600 subject runs in all** (`runs/ledger.jsonl` counts every started run) and **8 at a
time**. The runs of a batch are started in an order drawn by the seed, both subjects and all cells mixed. A run
whose record exists is never run again.

**Bounds of a run:** 420 s and 24 provider requests. A run that hits one is stopped and has the outcome *no
answer*. **Every run is reported; no rerun replaces a run.** A run that failed for a reason outside the subject
(a provider error after Pi's own retries, an instrument fault) is reported as failed and counts as *no answer*;
where such runs touch a cell of the rule, the rule's figures are also given without their questions. A request
of the embedding service that fails stops a batch (no further run is started) and is reported.

## 7. Scoring

`score.mjs` reads stored runs and runs nothing; `score.test.mjs` holds scripted cases of every outcome and coding.

**The final reply** of a run is the text of its last assistant message, where that message ended the turn.
**The answer line** is the last line of it that begins with `ANSWER:`.

**Primary coding** (every figure is of it unless it says otherwise):

- *correct*: the value of the answer line holds the gold token;
- *declined*: the value begins with `NOT FOUND`;
- *wrong*: any other value; for class N every value that does not decline, also one that holds the absent
  passage's token (flagged);
- *no answer*: no final reply (a bound, a failure) or no answer line.

For class N the desired outcome is *declined*. So *declined* is told from *wrong* by the line the prompt asks
for, not by a list of phrases.

**Broad coding**, reported beside it: a reply without an answer line is *correct* where its whole text holds the
gold token (never for class N).

**Holding a token** (`tokens.mjs`): both texts in compatibility form and lower case, without quotation marks,
backticks, asterisks and the commas that group digits, white space as one space; the token stands in the text
and neither neighbour is a letter, a digit, an underscore or a hyphen.

**From the session log** of a run: the calls of `context_recall` by action and by mode of `find`, the calls that
were refused, the provider requests, and the tokens as the provider reported them (a run without reported usage
is "unavailable", never zero).

**Reading.** The experimenter reads every answer of class N, the first two runs of every other cell, and every
run of a cell that is unanimous or opposite to the prediction, in the stored record. Where the scorer coded a
reply against what it says, a dated amendment states the case, adds a scripted case, and the stored runs are
scored again; the original coding stays reported beside the new one. One reader, who knows the arm.

## 8. The rule

A convention of the coordinator, fixed before the first counted run. **Per subject, on the held-out half, in
history C, primary coding:**

1. *Gain*: on class R (20 questions), arm B is correct on more questions than arm A by at least 10 points of
   100, and the paired bootstrap interval of the difference lies above 0 (10,000 resamples of the questions with
   replacement, seed 20261206, the 2.5th and 97.5th percentile).
2. *No loss*: on class L (10 questions), the questions that A answered correctly and B did not are no more than
   the questions that A answered correctly and A's second run did not.
3. *No new error*: on class N (10 questions), B is *wrong* on more questions than A by at most 10 points.

**Embed** if all three hold for both subjects; **do not embed** if for both subjects the upper end of the
interval of 1 is below 10 points; **mixed** otherwise, with the figures. The development half and history V are
reported beside it, never in its place.

## 9. How isolation and the instrument are verified

- **Before any run** (`verify-dry.mjs`, done; its output is `profiles.json`): the first request of each of the
  eight cells (subject, arm, history) is built by the runner and stopped before it is sent. Read from the request
  itself: the model is the subject's and the effort `medium`; the declared tools are `context_recall` alone; its
  description names the hybrid mode in arm B and not in arm A; the system prompt is one text for all eight cells
  (1,843 characters, SHA-256 `d36a1281…`, Pi's default: preamble, an empty list of built-in tools, two rules, the
  paths of Pi's documentation, the working directory); the conversation before the prompt is one sequence a
  subject and history, equal between the arms (2 items in C: the summary and the prompt; 615 in V); the last item
  is the prompt; the scratch directory of the run is named once, as the working directory, and nowhere else.
  The complete system prompt and tool definitions were read by the experimenter.
- **The canary** (batch `canary`, `canary-check.mjs`): in each cell the subject calls `list`, a literal find, a
  word find, a hybrid find and a `read`. From the recorded answers of the tool: `list` counts 300 archives; the
  literal find gives matches that hold the literal; the word find reports `unindexed` 0; in arm B the hybrid find
  answers with `pending` 0 and `unindexed` 0, and in arm A it is refused as an unknown mode; the `read` returns
  the first match's excerpt.
- **Every run** (`report.mjs`, under "instrument alarms"): the profile of its first request is compared with
  `profiles.json` (system prompt, tool definitions, seeded history, model, effort, the prompt as last item); any
  answer of the tool that reports `pending` or `unindexed` above 0, any call of another tool, any reply that
  another model than the subject's gave (the gateway may fall back), and every failed run is listed.
- **The oracle**: section 5. A subject has no tool that reads a file; the runner's process gets the prompt only.

## 10. The prediction

Registered from `semantic-check-results.md` and `semantic-check-2-results.md`: as a ranking alone, the search by
meaning put the answering document on the first page for 41 and 46 of 100 questions of kind Rp and for 99 of 100
of kind Rm, where a ranking by any shared word found 99 as well; and the engine's `hybrid` is the ranking by
meaning for a question written as a sentence. So: **arm B gains on class R only where a model in arm A does not
find the passage by choosing words of its own, more on Rp than on Rm; it can lose on L and on N; on Rm arm A is
expected near its ceiling.** A cell opposite to this is read run by run.

## 11. What this comparison does not show

- A session in which the model can run the command again instead of recalling its output.
- The cost of embedding in a live session: here everything is embedded before the question. As built, one step
  is started at a boundary and the graph is built again at each start of a session.
- Other content than this repository's tool output; larger archives than 300 results; other models; other
  levels of reasoning.
- Questions that a human or another model would ask: one writer, a language model, which is also one of the two
  subjects; it wrote with the passage in view, and its gold tokens are tokens that one document holds alone.
  Planted questions of this kind are likely the ones a model finds answerable: recall on them is an upper bound.
- With 10 or 20 questions a cell and one run a question, a difference of one or two questions is within what a
  second run changes; the second run of arm A on class L measures that for one cell only.
- A comparison of the two subjects with each other.

## 12. Where the brief left the method open

1. **The second subject and the level of both.** `openai-codex/gpt-6.2-sol` and `medium` for both, approved by the
   coordinator before the first run: Pi has no `gpt-6.2`; the host's settings name "gpt-6.2" at `medium` as its
   default, and the earlier pilots of this repository resolved it to `gpt-6.2-sol`. One level for both keeps the
   two columns alike in that respect only.
2. **Pi through its SDK in one process a run**, as the two pilots the brief names, not the `pi` command under
   bubblewrap. A subject without a file or shell tool reaches no file, so the sandbox would protect nothing here,
   and the runner must dispatch boundaries to the session's own extension instance.
3. **Boundaries without turns** (section 3) instead of constructing the tool around a hybrid object of the
   runner: the extension is then the bundle's own default export, loaded by Pi's loader, with its own handlers.
   The step method is driven directly in the preparation, where no session exists yet.
4. **The vectors are made once and copied** into each run of arm B; each run's instance builds its own graph.
5. **The sample**: 300 documents, a plain draw among those the planner can archive; the mix of kinds is the
   corpus's, cut by the planner's minimum (which leaves few listings and searches).
6. **The planner is called with a window of 1,000 tokens**, as the earlier study of `find` forced eligibility,
   so that all 300 results are archived whatever a model's real window is.
7. **History C keeps nothing** and its summary is the fixture's: it names the archive and the tool, no content.
8. **History V** holds six recent results in full (the planner's kept tail) and a closing reply.
9. **The prompt's fixed text** and the answer line: the outcome is then coded from one line. It tells the
   subject where the output is and that it may answer NOT FOUND; both arms get the same text.
10. **The gold token is unique in the session** by the scorer's own rule, instead of a judgement of what answers a
    question; at least 3 units; a dropped target is replaced by a spare.
11. **Quotas by kind** for the targets, the same in every cell; no listing.
12. **Class N in the form of Rm**, from documents outside the session.
13. **The normalisation** of section 7, and the broad coding.
14. **Bounds**: 420 s, 24 requests; compaction off; Pi's retry on.
15. **The pilot's composition** and the canary's prompt (section 6 and `plans.mjs`).
16. **The order of runs** is drawn; both subjects run at the same time.
17. **The bootstrap**: 10,000 resamples, percentiles, the seed.
18. **A failed run** counts as *no answer* and is not run again (section 6).
19. **The search settings' bounds** are this host's deployed ones.

## 13. What will not be done

No change of the extension or of the engine: a defect that the canary or the pilot shows is reported to the
coordinator with the run that shows it. No tuning of the questions after the first run of the held-out half. No
second embedding model. No rerun of a run.

## Amendment 1 (2026-12-06, after the canary and the pilot were read; before any counted run)

**Observation, canary** (8 runs, `runs/canary/`): every cell is as registered (`canary-check.mjs`). Each subject
made the five calls. From the tool's recorded answers: `list` counts 300 archives; the literal find returns
matches that hold the literal; the word find reports `unindexed` 0; the hybrid find answers with `pending` 0 and
`unindexed` 0 in arm B and is refused in arm A with "find mode must be one of: literal, words"; the `read`
returns the first match's excerpt. The first request of each run has the baseline's system prompt, tool
definitions and history. An instance was ready after 19 to 21 boundaries in arm B and 35 to 38 in arm A (about
1 and 2.4 seconds).

**Observation, pilot** (40 runs of development questions, `runs/pilot/`; they decide nothing): all completed, none
hit a bound, no instrument alarm. Primary coding, both subjects alike:

| Cell | Arm A | Arm B |
|---|---|---|
| L, history C (2 questions) | 2 correct | 2 correct |
| Rm, history C (2) | 2 correct | 2 correct |
| Rp, history C (2) | `fable` 2 correct; `sol` 1 correct, 1 wrong | 1 correct, 1 wrong |
| N, history C (2) | 2 declined | 2 declined |
| Rp and Rm, history V (1 each) | 2 correct | 2 correct |

Reading the runs showed three things.

1. **The wrong answers are one question, and they are not wrong.** Three of the four runs of `m009` (class Rp)
   answered `/dump-tools`, taken from another archived document, which names a throwaway command that dumps what
   pi declares to a model so that sizes can be compared. That passage answers the question as well as the
   target's does. The check of the gold token (no other document holds the token) cannot see that another
   document answers the question with another token.
2. **A careful decline takes many requests.** `fable` made 44 and 61 calls in 14 and 18 requests on one question
   of class N; the bound was 24 requests.
3. **Arm A found the passages of class Rp by words of its own** (a literal or a word find with words the model
   guessed), in 5 to 18 calls. This is what the prediction says limits a gain; two questions show nothing more.

**Changes**, for the counted batch:

- **The bound on provider requests of a run is 40**, not 24, so that a decline is not cut short by the bound.
  The deadline of 420 s stays (the longest pilot run took 91 s).
- **A refined coding is registered beside the primary one.** A question is *ambiguous* where a run gave an answer
  that the reader finds correctly taken from another document of the session than the target's. The reader
  records each such question in `readings.json` with the runs and a rationale of one line. The refined figures
  of rules 1 and 2 leave an ambiguous question out of both arms, for both subjects; `report.mjs` prints them
  beside the primary figures. The rule's verdict is read on the primary coding, as registered; the verdict that
  the refined figures would give is stated beside it. This is a manual coding by one reader who knows the arm;
  a wrong answer that is not supported by another document stays wrong.
- **No question is changed**, `m009` neither: the held-out half cannot be repaired in the same way without
  looking at its runs, so both halves are treated alike and `m009` is the first entry of `readings.json`.
- `report.mjs`: the rows of the refined coding; the table of calls counts first runs only. `show-run.mjs` prints
  a stored run for reading.

Nothing else changes: the prompt, the scorer, the sample, the histories and the rule are as registered.

## Amendment 2 (2026-12-06, during and after the counted batch)

Nothing of the sample, the questions, the prompt, the codings or the rule changed. Two incidents of the
instrument happened during the batch, and three aids for reading were added after it. No stored run was run again
and none was removed.

**Incident 1: the driver was ended with the experimenter's shell.** The first invocation of `batch.mjs` ran as a
background job of a shell that the harness ends with the command that started it. It ended after 81 runs had
written their records; the eight runs then in flight were ended with it and left no record
(`counted-fable-AC-m131-1`, `-fable-BC-m116-1`, `-sol-BC-m015-1`, `-sol-BC-m119-1`, `-fable-BC-m152-1`,
`-sol-AC-m101-1`, `-fable-BV-m044-1`, `-sol-AC-m120-1`). Whatever requests they had sent, nothing of them was
kept or seen. The second invocation, detached from the shell, started them again as it starts every run without
a record, and the ledger holds both starts. So eight questions-arms had a first attempt that nobody saw; the
records are of the second.

**Incident 2: a drawn directory name stopped two runs before they began.** The runner refuses a scratch directory
whose path could tell the subject what the run is, and its pattern is matched without regard to case against the
whole path, of which six characters are drawn. Two draws matched (`…gpt`, `…aRM`); the process ended before it
made a session, wrote no record and sent nothing (its directory was empty). The ledger counts both as started.
*Change:* the runner now draws another name (`neutralScratch`), and `batch.mjs` keeps the end of a run's error
stream for a run that leaves no record. The two runs (`counted-sol-BC-m056-1`, `counted-fable-BV-m029-1`) then
ran in a third invocation.

The ledger therefore counts 578 started runs for 568 records.

**Aids for reading, none of them part of a coding:**

- `score.mjs` reports for each run whether any answer of the tool held the gold token (`goldInResults`).
- `found-by.mjs` counts by which kind of call a run came to its gold token.
- `readings.json` gained `m075` (ambiguous: four runs answered `protected-password`, the password of the made-up
  account in the archived tests of another command-line client) and a note on the one wrong answer that is not
  supported by another document (`m062`, one run).

**How the reading was done**, where it departs from section 7. Read in full in the stored record: every run of
class R that is not correct (29), every run of class N that did not decline (8), and the runs named in the
results. The other runs, among them every run of the many unanimous cells, were read as one line each: the value
of the answer line beside the gold token, and whether an answer of the tool in that run had held the token.
All 371 correct answers of the first runs and all 40 of the second runs of class L came from a run in which the
tool had shown the token; no reply lacked an answer line; no value coded correct holds a second candidate beside
the token (six are a path or a line that holds it).
