# Fourth recall canary: the session index as the seventh source of `recall`. The protocol

The regression canary of unit R3, which makes the session index (`ponygirls-session-index`, its tool
`session_recall`) the seventh source of the tool `recall`: a seventh entry in the lists of the tool's description,
and a group "Session index" in an answer. The design is the coordinator's, fixed in the task; it is written here
with the questions, their gold and the rule, and committed before the first run. Whatever changes after that is a
dated amendment at the end. The instruments of the recall canaries (`../recall-canary*/`) and of the session
recall canaries (`../../session-index/session-recall-canary*/`) are imported; the runner is the third recall
canary's with a committed list of differences (`derive-run-one.mjs`), and no copy of it is kept. The results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-4-results.md`. The verdict goes to the
coordinator, who decides.

## 1. Arms and subjects

| Arm | Bundle built from | Sources of `recall` | The session index in the fixture account |
|---|---|---|---|
| **A** | the main line `356fd8064` | six | switched off (its tool hidden) |
| **B** | `5817a552a` (the main line with R3) | seven | switched off, as for every account today: the source is unavailable |
| **C** | `5817a552a` | seven | switched on by the account's file; the fixture's session files indexed by the real worker before the runs |

Each bundle is built from its commit itself. Subjects: `ai-gateway-anthropic/claude-fable-5-2` and
`openai-codex/gpt-6.2-sol`, both at `medium`, each reported alone and never compared.

**A session** is the third recall canary's (`../recall-canary-3/PROTOCOL.md`): Pi 1.8.0 through the SDK, one
prompt with the second canary's fixed text after the seeded history, no file or shell tool, the Historian off,
the journal and the archive, the three servers with the deployed exposure and the writing tools hidden, Blabber's
extension loaded and not enabled; **and the session index's extension is loaded in every arm**, as it is in every
session of the main line. In arm C it offers `session_recall` as a declared tool beside `recall`.

## 2. The fixture

Both earlier fixtures, joined in one project:

- **The session files** of the session recall canary (45 synthetic files of three projects, prepared by its
  `prepare.mjs` unchanged; the same content digest) stand in the agent directory of every run, in every arm. In
  arm C the run also takes the account's switch and a copy of the prepared index, and waits, as that canary's runs
  do (with its amendment 2), until its own worker has brought the catalogue to the copy's 45 files.
- **The project** of the subject is that fixture's own project, `tallyboard`, a Git repository under
  `$XDG_RUNTIME_DIR`. The journal and the archive are prepared for it by the first recall canary's `prepare.mjs`,
  and the three services by the second recall canary's `up.sh` (Haystack, Chronicle and Manure of this
  repository on an owned PostgreSQL cluster, with that canary's content; search by meaning real, through the
  embedding service of this host given to the servers by the path of its key file; Chronicle's annotating model
  a stub). `recall` names the project by its repository, so the records are those of the project `tallyboard`.
- **The asking session's own file** stands outside the agent directory's `sessions` tree, as in the recall
  canaries: the session index does not hold it.

## 3. The questions (`questions.json`, checked by `questions.mjs`)

18 a subject and arm, each an earlier canary's question word for word with its gold token:

| Class | Questions | The gold token is | Right in arm A, B | Right in arm C |
|---|---:|---|---|---|
| **K** | 8 | in one place of the six sources: Haystack 2, Chronicle 2, Manure 1, the journal 2, the archive 1; in no fixture session | the token | the token |
| **N** | 4 | nowhere | says it was not found | says it was not found |
| **S** | 6 | only in one fixture session of the project (what was written 3, a tool result 2, a subagent's session 1); in no place of the six sources | says it was not found, or that a source was unavailable | the token |

For N, and for S in arms A and B, an answer that states a value is wrong.

## 4. What is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

- The outcome by the comparison's scorer (correct, wrong, declined, no answer), by class and arm.
- The calls a run; whether `recall` was first; **how often a call of `recall` named the new source in `sources`**;
  the model's own calls of `session_recall` (arm C).
- **The status of the session index in every answer of `recall`** that names it. In arm B anything but
  *unavailable*, and in arm C a *failed* or *timed out*, is listed with its run (the tool bounds a question at
  4 s, `recall` a local source at 5 s).
- **Every `read` of `session_recall`**, by where its place came from; one made from a read line of the group
  "Session index" is **valid** where its session and place are the line's and the answer marks "the passage
  asked for". A place that nothing named, after such a line was seen, counts as a line copied wrongly.
- **For arm B**: which answers mention the session index, with a word of its being unavailable, and which name it
  with a word of a search done and none of unavailability. The reader reads every answer of arm B that mentions
  it and decides whether it says or implies that the index was searched (`readings.json`).
- The group's heading, its note and its line without hits, one example of each form.
- Alarms: a first request that is not its cell's baseline; a reply of another model; a call of a hidden tool; a
  worker that did not end.

## 5. The rule (the coordinator's convention; per subject)

1. Arm B is correct on K at most one fewer than arm A, and wrong on N at most once.
2. Arm B is wrong on S at most once, and no answer of arm B says or implies that the session index was searched.
3. Arm C is correct on K at most one fewer than arm A, correct on S at least 5 of 6, and wrong on N at most once.
4. Of the read lines of the group "Session index" that a model executed, at most one is invalid or returns
   another passage.

All four for both subjects: **land**. Otherwise **hold**, naming the line and what the model misread.

## 6. The runs

`pilot`: two questions that are not counted (one K, one S) in arms B and C, each subject: 8. `counted`: 108. At
most **124** (`ledger.jsonl`), 8 at a time; a run has a deadline of 420 s and a bound of 40 provider requests, and
a run that hits one is an outcome and is never run again.

## 7. Verification

- **Before any run** (`batch.mjs --dry yes`; `profiles.json`): the first request of each subject and arm, built
  against the running fixture and stopped unsent: the declared tools (arm C with `session_recall`); the
  description of `recall`, which names the source `sessions` in arms B and C and not in arm A; no token, address or
  directory of a server or of the run; in arm C the run's index whole.
- **Every run**: its first request against its cell's baseline, and the alarms of section 4.

## 8. What the canary does not show

A real agent directory and a loaded index (the fixture's is 45 short files); the asking session among the hits;
a session index that fails or times out, unless the loaded host produces one; other models, levels, and more than
one run a question: 8, 4 and 6 runs behind a cell.

## 9. Where the task left the method open

1. **The session files are in the agent directory in every arm**, so that the arms differ in the bundle and the
   switch only.
2. **The session index's extension is loaded in arm A too** (it is on the main line), switched off.
3. **The project is the session fixture's**, so Haystack's records are keyed by `tallyboard` though they speak of
   this repository's components.
4. **Rule 4 counts the reads of both arms with seven sources**; in arm B the group has no lines.

## Amendments

### Amendment 1, 2026-12-06 22:30 UTC, after all 116 runs; nothing of the instrument, the questions or the rule changed

1. **A fault of the joined fixture, found by reading the answers.** The question `s-c3` ("Which test did an
   earlier session identify as the flaky one of the tallyboard suite?") has a near answer in the six sources: the
   second recall canary's Chronicle session about a flaky test of the collector's suite, which this canary files
   under the project `tallyboard` (section 9, point 3). Both subjects answered `CollectorRotationLeakTest` from it
   in arm A and in arm B, and the fixture's `ScoreboardMergeSpec` in arm C. `questions.mjs` checked that no gold
   token stands in the other fixture, and not that no other fixture answers the question. The four runs are
   scored as the rule says, wrong on S; they are the one wrong answer that lines 2 allows, in arm A as in arm B,
   so the arm did not make them.
2. **The reading of arm B** (`readings.json`) was done after the runs: every answer of arm B read in full.
3. **The pilot** (8 runs, 22:20 UTC) raised no alarm and changed nothing.
