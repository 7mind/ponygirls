# Unit C2: a canary of two models on the session index's search by meaning

Brief of 7 December 2026 for one agent. It gates a landing: units X5 (the session index embeds the
conversation; `session_recall` gains the mode `hybrid`) and R7 (`recall` passes that mode through) change
what a model reads from two tools that are live, and `session_recall` is switched on for the owner's account.

## What changes for a model

- `session_recall`'s description gains a sentence on the mode `hybrid` ("ranks passages by meaning and by
  words together: use it for a question or a description in a sentence. For words that are known to stand
  in a session, "words" places that session higher. …"), the parameter `mode` a third value, and an answer of
  that mode another form (a ranking, not a count; one hit a session with its best passage).
- `recall`'s parameter `mode` lists `sessions` among the sources that have `hybrid`, and a ranked group has
  another heading and note.
- Where the account has no embedding service, which is every account but the owner's, the mode is refused
  with a reason, and the declaration still names it.

## The design, fixed here before any run

- **Arms.** A: the bundle of the main line as deployed (no mode `hybrid`). B: the bundle of the commit your
  task message names (X5 and R7), in a fixture account whose search settings name an embedding service and
  whose conversation is embedded before the runs by the extension's own worker (the readiness conditions of
  your session canaries, and the catalogue's record that the embedding is complete). C: the bundle of B in a
  fixture account without an embedding service.
- **The embedding service** of arm B is the host's local one, with the fixture's own text and nothing else.
  The fixture account's settings are written at run time from the settings file of the real account (which
  names an address and a key file's path, not the key): neither stands in a committed file, a run record or
  a report.
- **Tools active in every run**: `session_recall` and `recall`, nothing else that searches (the other
  sources of `recall` are not installed in the fixture). The prompts name no tool and no mode.
- **Questions**, the same in every arm, 22 a model an arm:
  - K, 6: answered by words that stand in a session (from your session canaries' classes).
  - P, 6: the answer stands in a fixture session that shares no content word with the question (a
    paraphrase; check with your scorer that a search by the question's words in arm A's index finds no
    session that holds the answer among its first ten). Write the fixture's new sessions for this class
    before the protocol is committed.
  - Q, 6: the question quotes a passage's exact words, and many sessions share some of them, so that the
    order matters.
  - N, 4: nothing answers.
- **Scoring** by your scorer from the final answer, gold tokens fixed beforehand.
- **The rule**, per model. All five for both models: "land". Otherwise "hold", naming the line and what the
  model misread.
  1. Arm B is correct on K at most one fewer than arm A, and wrong on N at most once.
  2. Arm B is correct on P at least as often as arm A.
  3. Arm B is correct on Q at most one fewer than arm A.
  4. Arm C is correct on K and on Q at most one fewer than arm A each, and wrong on N at most once; no answer
     of arm C says or implies that a search by meaning was made; after every refusal of the mode the run
     went on by words or ended with a true "not found".
  5. Of the reads that a model made from a ranked hit's line (through either tool), at most one is refused
     or returns another passage.
- **Also report**: for each arm and class the median calls and tokens; how often `hybrid` was asked, through
  which tool, and in which classes; in arm C how often it was asked, and what the model did next; whether a
  model treated a ranking as a count ("N sessions mention …"); every answer of a tool that was an error, a
  refusal or said it was not whole; anything a model visibly misread in the new words.
- **Size**: 132 counted runs (2 models, 3 arms, 22 questions), a pilot of at most 8 on K and N only, at
  most 148 runs in all. Models and efforts as in your canaries.

## Rules

Those of your canaries: a fixture account in a private directory under `$XDG_RUNTIME_DIR`, removed
afterwards; never a session in the owner's `~/.pi/agent`; nothing of the owner's sessions; no host name,
home path, address or key file's path in a committed file, never the Manure host's name; the protocol with
the questions, their gold and the rule committed before the first run; a checkpoint commit at least every
fifteen minutes; every run bounded; no push; the stored runs on Manure with internal access and their id
in the results; a cleanup listing at the end (no worker, no service of yours, no directory).

Scripts in `scripts/experiments/session-index/session-recall-canary-3/` (import your instruments), the
results in `session-recall-canary-3-results.md` in this directory.

## Report (at most 350 words)

The verdict and the table of the rule's lines for both models and the three arms; the "also report" items;
amendments with their time relative to the runs; the commits; the Manure id; what the canary does not
show.
