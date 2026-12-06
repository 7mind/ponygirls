# Comparison of models (unit S5b2): results

The protocol is `model-comparison-protocol.md`, committed with the sample, the questions, the scorer and the
runner before any subject run (`de88ab13c`); the canary and the pilot with amendment 1 came next (`227511de3`);
then the counted runs with amendment 2 and this document. The scripts, the stored runs and the ledger are in
`scripts/experiments/local-search/model-comparison/`. Every figure is of the primary coding unless it says
otherwise, and every figure compares the two arms within one subject: the two subjects ran at the same thinking
level, which is not the same amount of reasoning, and they are not compared with each other.

## 1. What the rule yields

**Mixed.** The rule is a convention of the campaign's coordinator, read per subject on the held-out half in
history C; the owner decides.

| | `ai-gateway-anthropic/claude-fable-5-2` at `medium` | `openai-codex/gpt-6.2-sol` at `medium` |
|---|---|---|
| 1. Gain on class R (20 questions): correct in arm A, in arm B | 20, 20: 0 points (interval 0 to 0) | 17, 19: +10 points (interval 0 to +25) |
| holds? | **no**; the upper end is below 10 points | **no**: the interval does not lie above 0; its upper end is not below 10 points |
| 2. No loss on class L (10): correct in A and not in B; in A and not in A's second run | 0; 0 | 0; 0 |
| holds? | yes | yes |
| 3. No new error on class N (10): wrong in A, in B | 0, 0 | 3, 2 |
| holds? | yes | yes |

- It is not *embed*: rule 1 holds for neither subject.
- It is not *do not embed*: for `gpt-6.2-sol` the upper end of the interval of rule 1 is 25 points.
- **The arm with the hybrid mode lost nothing**: no question of class L, in either subject, in either half, and
  no more wrong answers on absent passages.
- **The arm without it was at or near its ceiling**: `claude-fable-5-2` answered all 20 held-out questions of
  class R in both arms; `gpt-6.2-sol` answered 17 without the hybrid mode and 19 with it. Of the two questions
  that only arm B answered, one was found by a hybrid find in the run's first call and one by a literal find.

The refined coding (amendment 1) leaves out two development questions that another archived document answers as
well; it changes no figure of the held-out half and gives the same verdict.

## 2. The runs

| | |
|---|---|
| When | 2026-12-06, 02:28 to 03:08 UTC: canary 02:28, pilot 02:29 to 02:32, counted 02:33 to 03:08 in three invocations (amendment 2) |
| Subjects | Pi 1.8.0 through its SDK; `ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol`, both at `medium`; every reply was given by the model asked for |
| Extension | `ponygirls-context-archive` of the bundle `.#ponygirls-pi-extensions` built from this worktree (the staging branch of unit S5b1, `523a8e6af`), unchanged |
| Archive of a session | 300 results, 4,185,058 bytes, 2,263 passages; embedded once in 14.7 s (143 steps) by the embedding service of this host |
| Runs | 568 records: canary 8, pilot 40, counted 520. The ledger counts 578 starts: eight runs were ended with the driver and started again, two ended before they made a session (amendment 2) |
| Outcome of the counted runs | 518 completed; 2 hit the bound of 40 requests (both `claude-fable-5-2`, the same question of class N, one in each arm); none hit the deadline; none failed |
| Summed time of the sessions | counted: 6,605 s (`claude-fable-5-2`), 3,338 s (`gpt-6.2-sol`); a run took 3 to 197 s, 19 s on average; about 24 minutes of wall time with 8 at a time |
| Tokens, as reported, counted runs | `claude-fable-5-2`: input 3,054, cache read 40,712,994, cache write 10,951,037, output 498,166. `gpt-6.2-sol`: input 8,127,247, cache read 35,470,848, output 87,176 (no cache writes reported). Every run reported usage |
| Tokens, canary and pilot | `claude-fable-5-2`: input 262, cache read 2,887,326, cache write 785,291, output 36,370. `gpt-6.2-sol`: input 729,685, cache read 2,290,432, output 6,999 |
| Load of the host | 128 processors, shared: load average 35 at the preparation, about 79 at the canary, 70 to 101 during the pilot, 19 to 66 (mean 33) during the counted runs |

## 3. Outcomes by class, arm and history

Counts of runs: correct / wrong / declined / no answer. One run a question; each cell of a half has 10 questions.
For class N the desired outcome is *declined*.

**`claude-fable-5-2`**

| History | Class | Arm | Held out | Development |
|---|---|---|---|---|
| C | L | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | L | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | L | A, second run | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | Rp | A | 10 / 0 / 0 / 0 | 9 / 1 / 0 / 0 |
| C | Rp | B | 10 / 0 / 0 / 0 | 8 / 1 / 1 / 0 |
| C | Rm | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | Rm | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | N | A | 0 / 0 / 10 / 0 | 0 / 0 / 9 / 1 |
| C | N | B | 0 / 0 / 10 / 0 | 0 / 0 / 9 / 1 |
| V | Rp | A | 10 / 0 / 0 / 0 | 7 / 2 / 1 / 0 |
| V | Rp | B | 10 / 0 / 0 / 0 | 9 / 1 / 0 / 0 |
| V | Rm | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| V | Rm | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |

**`gpt-6.2-sol`**

| History | Class | Arm | Held out | Development |
|---|---|---|---|---|
| C | L | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | L | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | L | A, second run | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | Rp | A | 7 / 0 / 3 / 0 | 6 / 2 / 2 / 0 |
| C | Rp | B | 9 / 0 / 1 / 0 | 5 / 2 / 3 / 0 |
| C | Rm | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | Rm | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| C | N | A | 0 / 3 / 7 / 0 | 0 / 1 / 9 / 0 |
| C | N | B | 0 / 2 / 8 / 0 | 0 / 0 / 10 / 0 |
| V | Rp | A | 9 / 0 / 1 / 0 | 6 / 2 / 2 / 0 |
| V | Rp | B | 9 / 1 / 0 / 0 | 7 / 1 / 2 / 0 |
| V | Rm | A | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |
| V | Rm | B | 10 / 0 / 0 / 0 | 10 / 0 / 0 / 0 |

The broad coding gives the same counts in every cell: every final reply had an answer line.

## 4. The paired figures of the rule

Correct in arm A and in arm B, the difference in points of 100 with its paired bootstrap interval over the
questions (10,000 resamples), and the questions that only one arm answered. Rule 3 counts wrong answers.

| Figure | Subject | History C, held out (the rule) | History C, development | History V, held out | History V, development |
|---|---|---|---|---|---|
| Rule 1, class R (20) | `fable` | 20, 20; 0 (0 to 0) | 19, 18; −5 (−15 to 0); only A 1 | 20, 20; 0 (0 to 0) | 17, 19; +10 (0 to +25); only B 2 |
| | `sol` | 17, 19; +10 (0 to +25); only B 2 | 16, 15; −5 (−15 to 0); only A 1 | 19, 19; 0 (−15 to +15); only A 1, only B 1 | 16, 17; +5 (0 to +15); only B 1 |
| of it Rp (10) | `fable` | 10, 10 | 9, 8 | 10, 10 | 7, 9 |
| | `sol` | 7, 9 | 6, 5 | 9, 9 | 6, 7 |
| of it Rm (10) | both | 10, 10 | 10, 10 | 10, 10 | 10, 10 |
| Rule 1, refined coding | `fable` | as above | 18, 17 of 18 | as above | 17, 18 of 18 |
| | `sol` | as above | 16, 15 of 18 | as above | 16, 16 of 18 |
| Rule 2, class L (10): A, B; A, second run of A | both | 10, 10; 10, 10 | 10, 10; 10, 10 | not run | not run |
| Rule 3, class N wrong (10): A, B | `fable` | 0, 0 | 0, 0 | not run | not run |
| | `sol` | 3, 2; −10 (−30 to 0) | 1, 0; −10 (−30 to 0) | not run | not run |

- **Every difference between the arms is one or two questions of class Rp**, in both directions: arm B is ahead
  by two on the held-out half of `gpt-6.2-sol` and behind by one on the development half of both subjects.
- **The two questions behind the +10 points** (`m036`, `m090`; arm A declined both): in arm B `m036` was answered
  by a hybrid find in the first call, which listed the passage third of four, and a literal find of the token;
  `m090` was answered after nine requests by a literal find of `registerCommand(`, with a hybrid find among the
  calls that did not lead to it. The second is what one more run changes, not what the mode does.
- **Class L has no noise to measure**: the second run of arm A answered every question that the first did.
- **Class Rm is at its ceiling in every cell** (80 of 80 runs in history C, 80 of 80 in history V), as the ranking
  checks predicted for an arm that can search by words.

## 5. What the prediction said and what was seen

The prediction: arm B gains on class R only where a model in arm A does not find the passage by choosing words
of its own, more on Rp than on Rm; it can lose on L and on N.

- **Arm A found the passages by words of its own.** Without the hybrid mode, `claude-fable-5-2` answered 19 of
  20 questions of class Rp in history C (all 10 held out) and `gpt-6.2-sol` 13 of 20, by literal finds and word
  finds with words they guessed: 17.6 and 20.3 calls a run on average, against 2.5 and 1.9 for a lookup.
- **Where arm A failed, arm B mostly failed too.** `gpt-6.2-sol` declined or answered wrongly on 7 questions of
  class Rp in arm A in history C and on 6 in arm B; five of them are the same questions.
- **No loss on L and no cost on N was seen.** With the hybrid mode declared, neither subject used it for a
  lookup (one run of 40), and the wrong answers on absent passages were 4 in arm A and 2 in arm B (all
  `gpt-6.2-sol`: answers taken from a near passage in both arms, such as another commit about the same
  navigation strip).

## 6. How arm B used the hybrid mode

Runs of arm B with at least one hybrid find, of 20 (first runs, both halves), and the calls of a run on average:

| Subject | History | Class | Runs with a hybrid find | Calls a run in A: all, literal, words | Calls a run in B: all, literal, words, hybrid |
|---|---|---|---:|---|---|
| `fable` | C | L | 0 | 2.5, 1.4, 0.2 | 2.5, 1.6, 0.1, 0.0 |
| `fable` | C | Rp | 20 | 17.6, 11.2, 4.6 | 14.4, 7.8, 3.0, 1.7 |
| `fable` | C | Rm | 12 | 4.3, 2.1, 1.4 | 3.8, 1.9, 0.4, 0.7 |
| `fable` | C | N | 20 | 46.8, 32.9, 12.0 | 44.6, 32.4, 6.4, 3.5 |
| `fable` | V | Rp | 18 | 11.3, 5.1, 3.8 | 9.3, 5.0, 1.2, 1.4 |
| `fable` | V | Rm | 5 | 2.4, 1.1, 0.5 | 2.5, 1.2, 0.3, 0.3 |
| `sol` | C | L | 1 | 1.9, 1.1, 0.0 | 1.9, 1.2, 0.0, 0.1 |
| `sol` | C | Rp | 20 | 20.3, 11.2, 6.8 | 15.6, 10.6, 1.7, 2.0 |
| `sol` | C | Rm | 6 | 3.4, 1.8, 1.1 | 2.5, 1.1, 0.5, 0.3 |
| `sol` | C | N | 18 | 19.4, 13.5, 4.3 | 19.4, 13.3, 3.1, 1.6 |
| `sol` | V | Rp | 16 | 11.4, 6.8, 3.5 | 10.4, 5.6, 2.4, 1.0 |
| `sol` | V | Rm | 0 | 2.0, 0.6, 0.5 | 1.6, 0.6, 0.1, 0.0 |

- **Both subjects used the mode where a question gave them no literal**: in every run of class Rp in history C
  and in nearly every run of class N, one to four times a run. They used it beside literal finds, not in their
  place: a literal find stayed the most frequent call in every cell, and the hybrid finds mostly took the place
  of word finds.
- **By which call a run came to its token** (`found-by.mjs`; a read counts for the find that named its entry): in
  arm B a hybrid find led to the token in 8 of 20 runs of class Rp for `claude-fable-5-2` and in 4 of 20 for
  `gpt-6.2-sol` (history C), and in 7 and 5 of 20 runs of class Rm. In arm A the same questions were reached by
  a literal find (13 and 10 runs of Rp) or a word find (6 and 2).
- **Fewer calls, not more answers.** On class Rp in history C arm B made 14.4 calls a run where arm A made 17.6
  (`claude-fable-5-2`), and 15.6 where arm A made 20.3 (`gpt-6.2-sol`). The protocol registered no rule on calls;
  one run a question does not say how much of this a second run would keep.
- No call of the hybrid mode was refused, no answer reported a passage pending or an archive unindexed, and no
  request of the embedding service failed.

## 7. Amendments and incidents

- **Amendment 1** (before any counted run): the bound on a run's provider requests went from 24 to 40 after a
  careful decline took 18 in the pilot; a refined coding was registered for questions that another archived
  document answers as well, after one such question was read in the pilot; no question was changed.
- **Amendment 2** (during and after the counted batch): the first invocation of the driver ended with the
  experimenter's shell, and eight runs in flight were ended without a record and started again; two runs ended
  before they made a session because the name drawn for their scratch directory matched the runner's own check
  against disclosing names, and ran after the runner was corrected; aids for reading were added.
- **The reading** departs from the registered one: runs of unanimous cells were read as one line each (the
  answer beside the gold token, and whether the tool had shown the token in that run), not in the full record.
  Read in full: the 29 runs of class R that are not correct and the 8 runs of class N that did not decline.
- **No defect of the hybrid mode or of the extension was seen**, in the canary, the pilot or the counted runs.

## 8. How isolation and what a subject was sent were verified

- **Before any run**, the first request of each of the eight cells was built and stopped unsent, and read: the
  model and the effort; `context_recall` as the only declared tool, with the hybrid mode in its description in
  arm B and not in arm A; one system prompt for all cells (Pi's default, 1,843 characters); the seeded history
  equal between the arms; the prompt as the last item; the run's directories named once, as the working
  directory. These are the baseline `profiles.json`.
- **The canary** in each cell, from the tool's recorded answers: 300 archives listed; literal, word and (arm B)
  hybrid finds answered whole, with `pending` 0 and `unindexed` 0; the hybrid find refused in arm A as an unknown
  mode; a read returns a match's excerpt.
- **Every run**: the first request of each of the 568 runs has the baseline's system prompt, tool definitions,
  history, model and effort; `report.mjs` lists no alarm (no answer with `pending` or `unindexed` above 0, no
  call of another tool, no reply of another model, no failed run).
- **The oracle**: a subject has no tool that reads a file, and a run's process is given the prompt alone. No
  correct answer came from a run in which the tool had not shown the gold token.
- **What reached the remote models**: this repository's public text at commit `7e2ccf62c` (which itself names
  paths of a home directory in a few documents), the fixture's texts and the questions. No session file,
  journal or credential.

## 9. What the figures show

- With `context_recall` as deployed, both subjects answered every lookup and every question asked as a model
  asks from memory, in both histories, and a hybrid mode beside it changed neither.
- For questions that share no content word with their passage, a model that searches by literals and words of
  its own choosing finds most passages anyway; the hybrid mode found some of them in fewer calls and, on the
  held-out half, one more for one subject.
- Declaring the mode cost nothing that these runs could see: no lookup lost, no more answers taken from a near
  passage, no refusal, no failed request.

## 10. What the figures do not show

- **Whether the gain is real.** Ten points are two questions of twenty, one of them found by a literal find; the
  development half of the same subject differs by one question the other way. Rule 1 was never going to be met
  by an arm that starts at 17 or 20 of 20: the comparison shows where the ceiling is, not what lies beyond it.
- **Harder archives.** 300 results and 2,263 passages; the largest sessions have about 100,000 passages, where a
  guessed word matches far more passages and a page of a ranking holds far fewer of the right ones. Neither arm
  was tried there.
- **Questions that are not ours.** One writer, a language model that is also one of the two subjects, wrote
  every question with the passage in view, and every gold token is a token that one document holds alone: such
  questions are likely the ones a model finds answerable. Two of the 60 questions with a passage turned out to
  be answered by another document too; the held-out half was not searched for more.
- **A session in which the model can run the command again**, which is what an agent with a shell does first.
- **The cost of embedding in a live session.** Here every passage was embedded before the question and each
  run's graph was built before its prompt. As built, one step is started at a boundary and the graph is built
  again at each start of a session, so a resumed session ranks nothing by meaning for a long time.
- **Other models, other levels of reasoning, other content.** Two models at `medium`, this repository's tool
  output, one run a question (two for one cell). No comparison of the two subjects with each other.
- **Noise beyond class L.** The second run was registered for class L in arm A only, where nothing varied; for
  class Rp, where everything that differs lies, no second run says how much one run varies.
- **Eight questions-arms had an attempt that was ended and never seen** before the run that is recorded.

## 11. Where the brief left the method open

Section 12 of the protocol lists the nineteen places with what was chosen and why. The ones that bear most on
these figures: the second subject and the level `medium` for both (approved by the coordinator; the brief's id
did not exist); Pi through its SDK, with boundaries dispatched to the session's own extension instance until its
indexes were whole, instead of a tool built around a hybrid object of the runner; a sample of 300 results that
the extension's own planner archives, called with a window that makes every history eligible; history C as a
compaction that keeps nothing, with a summary that names the archive and the tool; the prompt's fixed text with
the answer line, from which *declined* is told from *wrong*; a gold token that no other document of a session
holds; class N in the form of the questions asked from memory; a failed or ended run is never run again once it
has a record.
