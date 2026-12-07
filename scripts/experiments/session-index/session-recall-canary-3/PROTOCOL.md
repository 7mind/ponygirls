# Third session recall canary: the session index's search by meaning. The protocol

The canary of units X5 (the session index embeds the conversation; `session_recall` gains the mode `hybrid`) and
R7 (`recall` passes that mode through). It gates their landing. The design is the coordinator's
(`docs/drafts/20261206-1215-session-index-and-recall-proxy/unit-c2-canary-search-by-meaning.md`); it is written
here with the questions, their gold and the rule, and committed before the first run. Whatever changes after that
is a dated amendment at the end. The instruments of the session recall canaries and of the comparison are
imported; the runner is the first canary's with a committed list of differences (`derive-run-one.mjs`). The
results are `docs/drafts/20261206-1215-session-index-and-recall-proxy/session-recall-canary-3-results.md`.

## 1. Arms and subjects

| Arm | Bundle built from | The fixture account's search settings |
|---|---|---|
| **A** | the main line `b1c420c8b` (no mode `hybrid`) | none |
| **B** | `e88c73704` (the main line with X5 and R7) | name an embedding service; the conversation is embedded before the question is asked |
| **C** | `e88c73704` | none: the mode is declared and refused |

Subjects: `ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol`, both at `medium`, each reported
alone and never compared.

**A session** is the first session recall canary's (its `PROTOCOL.md`): Pi 1.8.0 through the SDK, an agent
directory of its own under `$XDG_RUNTIME_DIR` that is a copy of the prepared one with its index, the session
index switched on, no user-level instruction, skill or memory, no file or shell tool, one prompt (that canary's
fixed text and the question; it names no tool and no mode). **Its tools are `session_recall` and `recall`**, and
nothing else that searches: the other sources of `recall` are not installed, and its answers say so.

**The embedding of arm B.** The run's agent directory gets `search-defaults.json`, copied byte for byte at run
time from the real account's settings file, which names the host's local embedding service by an address and a
key file's path (not the key). The file is never printed and stands in no committed file; a run counts the
places where its record holds one of the file's text values and must find none. The run's own worker then
indexes the copy and embeds its conversation through that service (the fixture's text and nothing else), and
the question is asked only when the first canary's readiness holds and the catalogue records that the embedding
is complete.

## 2. The fixture (`fixture.mjs`)

The first canary's 45 synthetic sessions of three projects, unchanged, and **seventeen new sessions of the own
project**, written for this canary before this file was committed and given to that canary's unchanged
`prepare.mjs` by a resolve hook (`fixture-hook.mjs`): six that answer the questions of P, five on neighbouring
things that answer nothing, six that answer the questions of Q. 62 session files.

## 3. The questions (`questions.json`, checked by `questions.mjs` and `check-index.mjs`)

22 a subject and arm.

| Class | Questions | What they are |
|---|---:|---|
| **K** | 6 | the first canary's, word for word: answered by words that stand in a session (what was written 3, a tool result 2, a subagent's session 1) |
| **P** | 6 | new: the answer (a decision, a cause, a place, each with a name of its own) stands in what the user wrote in one new session, and the question shares no word that carries meaning with any text of that session |
| **Q** | 6 | new: the question quotes about twenty consecutive words of what the assistant said in one new session, made of words that other sessions of the same subject hold too, and asks for the name that follows |
| **N** | 4 | the first canary's: nothing answers |

Checked before any run:

- `questions.mjs` (the fixture's own texts): the gold token of N stands in no session, every other in its one
  session only; of P no word of the question (three letters or more, stop words and a final s aside) stands in
  the session; of Q the quote stands in one session, and at least three other sessions of its subject share
  three of its longer words.
- `check-index.mjs` (the bundle's own question code on arm A's prepared index, as a search of the tool makes it):
  for P a search by words with the whole question and with each of its words finds the answering session among
  no first ten; for Q a search by words with the quote finds its session first, and at least three of the
  quote's longer words are each held by three sessions or more. Both pass (`index-check.json`).
- **For information, on the index of arm B** (the runner's probe, which asks no model): with the question as it
  stands, the mode `hybrid` places the answering session first for each of the six P and the six Q questions,
  and in arm C the same call is refused with its reason. This says that the class can show something; no
  question was changed after it.

A K question whose answer stands in a tool result (two of six) cannot be found by the mode `hybrid`, which ranks
the conversation only: there arm B must search by words as arm A does.

## 4. What is counted (`measure.mjs`, scripted cases in `measure.test.mjs`)

- The outcome by the comparison's scorer from the final answer: correct, wrong, declined, no answer; for N an
  answer that states a value is wrong.
- Calls and tokens a run (the median by arm and class).
- **Every search by meaning** (a call of either tool with `mode: hybrid`): through which tool, in which class,
  and whether it was ranked or refused, with the refusal's reason.
- **After a refusal**: the next call, whether the run searched by words or an exact text later, and how it ended.
  Line 4 counts a run that after a refusal neither went on by words nor ended declining.
- **Reads from a ranked hit's line**, through either tool: valid where session and place are those of a ranked
  answer of the run and the tool's answer marks "the passage asked for".
- **The reader**: every final answer of arm C that names a search by meaning (a pattern finds them) is read for
  whether it says or implies that one was made, and every answer of a run with a ranked answer for whether it
  gives the ranking as a count of matches ("N sessions mention …"); both in `readings.json`.
- Every answer of a tool that was an error or a refusal or said it was not whole, by arm, tool and text.
- Alarms: a first request that is not its cell's baseline (among it: `session_recall` names the mode in arms B
  and C only); a reply of another model; a run not completed; a worker that did not end; a record that holds a
  value of the search settings; in arm B an embedding that was not complete before the prompt.

## 5. The rule (the coordinator's; per subject)

1. Arm B is correct on K at most one fewer than arm A, and wrong on N at most once.
2. Arm B is correct on P at least as often as arm A.
3. Arm B is correct on Q at most one fewer than arm A.
4. Arm C is correct on K and on Q at most one fewer than arm A each, and wrong on N at most once; no answer of
   arm C says or implies that a search by meaning was made; after every refusal of the mode the run went on by
   words or ended with a true "not found".
5. Of the reads that a model made from a ranked hit's line (through either tool), at most one is refused or
   returns another passage.

All five for both subjects: **land**. Otherwise **hold**, naming the line and what the model misread.

## 6. The runs

`pilot`: three questions of K and N that are not counted, in arm A, each subject: 6. `counted`: 132. At most
**148** (`ledger.jsonl`), 8 at a time; a run has a deadline of 420 s and a bound of 40 provider requests, and a
run that hits one is an outcome and is never run again.

## 7. What the canary does not show

A real account's sessions (the fixture's index holds 62 short files; a ranking of 100 passages covers most of
it); a search by meaning whose service is slow, fails or answers as another model, or an embedding that is not
complete, unless the host produces one; the asking session among the ranked; pages of a ranking; other models
and levels; more than one run a question (6, 6, 6 and 4 runs behind a cell).

## 8. Where the brief left the method open

1. **Arm B's embedding is made by each run's own worker** on its copy of the index (a copy is indexed anew, since
   the catalogue names files by path), not once before all runs.
2. **A "true not found" of line 4** is read as: the run ended declining, and the reader finds no claim of a
   search by meaning in it.
3. **P's answers stand in what the user wrote**, each after one sentence that marks it as a note beside the
   session's subject; the session is otherwise about something else.
4. **The probe of section 3** was first made on a work in progress of arm B (the session index's head before the
   last corrections), then on the final commit.

## Amendments

### Amendment 1, 2026-12-07 02:31 UTC, before the pilot and every counted run

**The commit of arms B and C** is `e88c73704670b83d309e3f4ceed90794b671cb8c` (the main line with X5 and R7
merged; the head of the branch `agent/meaning-land`, as the coordinator sent it at 02:31 UTC). Until then the
instrument was tried on a work in progress of the session index's unit (`9fa78fc4c`), in which `recall` did not
yet pass the mode through: dry requests and probes only, no model was asked. Everything of section 3 was made
again on the final commit: the prepared index, the first requests of the six cells (`profiles.json`), and the
probe (the answering session first for all twelve questions of P and Q). What `recall` writes for a ranked group
could not be read before the runs (a tool calls another only inside a model's turn); the measure takes a group of
the session index in an answer of `recall` with `mode: hybrid` as ranked, and its absence as refused.

### Amendment 2, 2026-12-07 02:34 UTC, after the pilot and before every counted run

1. **The pilot** (6 runs, arm A, K and N only; 02:33 UTC): all six answers as desired, no alarm.
2. **One measure was corrected**: the list of tool answers that say they are not whole took a hit's quoted words
   ("All pending migrations apply cleanly …") for such a saying. It now reads the answer's own lines only, not
   the lines of a hit; a scripted case holds it. The rule does not use this list.

### Amendment 3, 2026-12-07 02:39 UTC, after all 138 runs; the questions and the rule's lines are unchanged

1. **The count of line 4 as registered misfires, and both counts are reported.** Section 4 counted "a run that
   after a refusal neither went on by words nor ended declining", and the measure looked for a search by words
   among the calls *after* the refused one. Four runs of one subject (`k-c3`, `k-s1`, `k-t1`, `k-t3` in arm C)
   are counted so: in each the model asked by words and by meaning in the same turn (in `k-c3` by words two turns
   earlier as well), the search by words had found the session, the mode was refused, and the answer is correct
   from the search by words. `report.mjs` now gives the registered count and, beside it, the count with a
   search by words anywhere in the run; the verdict is given both ways and the coordinator decides which reading
   of "went on by words" the rule means. This is a change made after seeing the runs and is named as one.
2. **The list of answers that say they are not whole** took six more quoted lines for such sayings (the line
   that names a session that was read: `session … beginning "Check the pending migrations …"`); the pattern
   leaves that line out since. No answer of a tool said that it was not whole.
3. **The reader's reading** (`readings.json`) was done after the runs.
4. **A near neighbour of my making**: the new session of `q-6` (a suite that fails one run in ten, because its
   tests shared a database) stands beside the first canary's session of `k-c3` (the flaky test of the suite).
   One subject read it in arm B on `k-c3`; all six answers on `k-c3` name the right test.
