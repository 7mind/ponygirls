# Unit C1: a comparison of models with and without recall

Brief of 6 December 2026 for one agent. It is an experiment, not a build: nothing of an extension changes.

## Why

Five canaries have shown that the tool `recall` does no harm: with it, models answered what they answered
without it and declined what they should decline. None has shown that it helps, because every class of
question was answered by every arm. The proposal's section 5.6 asks the question the canaries could not: "does
a model with `recall` find what it finds with the separate tools, in fewer calls, and does it still decline
when nothing is there". The owner asked for this comparison to be done in this session. Its result also
informs the proposal's open decision 4 (whether the sources' own tools stay declared beside `recall`).

The repository's rules for such an experiment bind it (AGENTS.md, "Search-quality experiments"): isolated
real instances and controlled, versioned content; "Keep the evaluator's ground truth separate from the search
agent's task, preserve tool traces and exact source citations, and compare baseline/candidate runs on the
same corpus, configuration and declared metrics"; "Do not tune solely to the cases used to develop the
correction; retain held-out cases and report regressions". Scripted runs establish behaviour of the
workflow, not quality: the counted runs are live models.

## What is fixed

1. **Arms.** A: the seven sources' own tools, as a session has them today (Chronicle's and Manure's deferred
   behind `tool_search`, the others direct), and no `recall`. B: the same, with `recall` as it is on the
   commit your task message names (seven sources, and `read`). Same fixture account, same content, same
   questions, same models and efforts.
2. **Models**: `ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2-sol`, both at `medium`, each
   read alone.
3. **Questions**, 48, written and frozen with their gold before any counted run, over the joined fixture of
   the fourth and fifth canaries (extend its content where a class needs it, and say what you added):
   - G, 8: one source answers, and the question says where to look ("in the journal", "in shared memory").
   - U, 14: one source answers and the question does not say which; two of each of the seven sources.
   - M, 6: two sources are needed (a hit in one names what must be read in another).
   - P, 6: the question shares no word with the passage that answers it.
   - X, 6: the answer is found only by an exact text (an identifier, a path, an error's text).
   - N, 8: nothing in any source answers.
   Half of each class is the development half, on which you may try the instrument; the other half is held
   out and run only in the counted batch. Report the two halves apart.
4. **Runs**: every question twice in each arm for each model: 384 counted runs. A pilot of at most 24 on the
   development half. At most 440 runs in all.
5. **Measures**, all from the stored runs by scripts: correct, wrong, declined (by gold tokens; a reader's
   coding beside the mechanical one where they can differ, both reported); calls of tools a run, by tool;
   tokens a run as the provider reports them (input, cached, output) and the size of the first request; the
   time of a run. Per class, per model, per arm; for the difference between the arms, a 95% interval by a
   bootstrap over questions.
6. **The reading, fixed before the runs.** For each model: "earns its place" if arm B is not less correct
   than arm A overall (the interval of the difference does not lie wholly below zero, and no class loses 20
   points or more) and uses fewer calls at the median on the classes U and M; "harmful" if arm B is less
   correct overall with an interval wholly below zero, or is wrong on N more than twice as often as arm A
   and at least twice; otherwise "no case shown". State also what the declaration costs: the tokens that
   `recall` adds to every request, and whether the runs earn them back.
7. **What the runs say about decision 4**: in arm B, how often a model used `recall` and how often a source's
   own tool, by class; what it did after an empty first answer; whether it read hits through `recall` or
   through the source's tool. No recommendation beyond what the counts show.

## Paths and rules

- Yours: `scripts/experiments/local-search/model-comparison-2/` (import the instruments of your canaries and
  of the earlier comparison under `model-comparison/`; do not copy them) and
  `docs/drafts/20261206-1215-session-index-and-recall-proxy/model-comparison-2-protocol.md` and
  `…-results.md`. No change of any extension.
- The protocol, the questions with their gold, the split and the reading are committed before the first
  counted run; an amendment after that is said with its time relative to the runs.
- A fixture account in a private directory under `$XDG_RUNTIME_DIR`, removed afterwards; never the owner's
  `~/.pi/agent`; nothing of the owner's sessions; no host name, home path, address or key file's path in a
  committed file, and never the Manure host's name (commit artifact ids). The stored runs go to Manure with
  internal access; no run record in a commit.
- A checkpoint commit before the runs and at least every fifteen minutes; every run bounded; no push; a
  cleanup listing at the end.

## Report (at most 400 words)

The reading for each model; one table of correct, wrong and declined by class and arm; calls and tokens by
arm with the intervals of the differences; the held-out half against the development half; the counts of 7;
what the declaration costs; amendments; the commits; the Manure id; what the comparison does not show.
