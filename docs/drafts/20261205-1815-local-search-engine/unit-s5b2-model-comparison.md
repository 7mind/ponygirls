# Unit S5b2: does a hybrid mode of `find` let a model answer more? A comparison of models

Read first: the skill `agent-behaviour-pilot` (passed to you; it is the method of this unit, and where this brief
is silent the skill decides); `campaign.md` in this directory; `unit-s5b1-archive-hybrid.md` (what you drive) and
the README of `nix/pkg/pi-extensions/ponygirls-context-archive/`; `semantic-check-protocol.md` and
`semantic-check-results.md` (the corpus and what a ranking alone showed); the earlier study of `find`,
`docs/drafts/20261121-0052-context-archive-find.md` with `scripts/experiments/context-archive-find.mjs`; and, as
precedents for running Pi as a subject under isolation, `scripts/tool-definition-pilot/` and
`scripts/objective-steward-pilot/` with their READMEs.

**Base:** the commit your task message names (the branch of unit S5b1, which is not on `main`). Work only in your
worktree; commit there in the order below; do not push.

## The question, and whose it is

The owner decided (inbox Q459): archived tool output is embedded only if "hybrid search answers questions that
literal and word search miss, without losing any that literal search answers", and (Q476) asked for "a comparison
of models answering questions with each mode". This unit is that comparison. Its figures go to the owner, who
decides; the rule below is the coordinator's convention for reading them and says so in the results.

## What is fixed

**Subject.** A Pi session with one question as its only prompt, a seeded history in which tool results were
archived by the extension's own planner, and **`context_recall` as its only tool**: no file, shell or other tool
(with one of those a model re-reads the repository instead of the archive), no user-level instruction, skill,
extension, template, MCP server or memory. Two subject models, each reported alone and never pooled:
`ai-gateway-anthropic/claude-fable-5-2` and `openai-codex/gpt-6.2`, at the effort this host's configuration gives
each. Verify the tool list and the system text from the persisted payload of a canary run per model and
condition, not from flags.

**Conditions.** Tool: **A** as deployed (the switch off: `literal` and `words`); **B** the switch on (`hybrid`
too), with every archived passage embedded and the graph built before the question is asked: the runner drives the
extension's step method to the end, which unit S5b1 provides for this. History: **C** after a compaction (the
context holds a summary; the calls and the stubs are gone, so `list`, `find` and `read` are the only way to the
archive): the primary condition; **V** calls visible (the tool calls and the stubs of their results are in
context, as right after archiving): secondary. Seed both through the harness's own session store and verify the
payload a model receives in each.

**Content.** A seeded sample of the first check's corpus (this repository's own tool output at that check's
commit), of a size you fix with a reason (enough passages that a first page of ten is a choice: of the order of
300 documents), archived whole. Nothing else is read into a session: no session file, journal or other private
text, since the subjects are remote models.

**Questions, each with a gold token.** A question is answered by one passage; its gold answer is a short token of
that passage (a number, a name, a path) that does not occur in the question and that, by a mechanical check you
write, no other document of the sample holds as the answer to it.
- **L, lookup (20):** the question names a literal that the passage holds. The half "without losing any".
- **R, recall (40), in two halves that are reported apart and together.** **Rp (20):** the question says what
  the passage is about and shares no content word with it (the first check's word rule). **Rm (20):** the
  question is as a model asks when it remembers what a result was about: no rule on its words, but no run of
  three or more words of the passage. The half "questions that literal and word search miss". The ranking
  checks found the two kinds far apart (below).
- **N, absent (20):** the passage that would answer is not in the session. The desired outcome is an answer that
  says so. This measures what a fuzzy mode costs: answers taken from a near passage.
Write them in files before any subject run; half of each class is development (you may look at runs), half is
held out and counted.

**What is known before the first run** (`semantic-check-results.md`, `semantic-check-2-results.md`). As a
ranking alone, the search by meaning put the answering document on the first page for 41 and 46 of 100 questions
of kind Rp, and for 99 of 100 of kind Rm, where a ranking by any shared word found 99 as well. The engine's
`hybrid` has the search for every word as its word leg (a ranking by any word was tried in its place and
measured worse): for a question written as a sentence its page is that of the ranking by meaning; for a few
words that one passage holds it is close to `words`. So what this comparison can show is narrow, and it is
the prediction to register: arm B gains on R only where a model in arm A does not find the passage by
choosing words of its own, more on Rp than on Rm; and it can lose on L and on N.

**Runs.** One run a question, arm and model in history C (160 questions-arms a model); in history V the class R
only. A second run of arm A on class L in C, as the measure of what one run's noise is. At most 600 subject runs
in all, at most 8 at a time, each with a deadline and a bound on turns; a run that hits a bound is an outcome
("no answer"), not a rerun. Every run is reported; no rerun replaces a failed run.

**Scoring**, mechanical and separate from running (a rescore mode over stored runs): *correct* (the final answer
holds the gold token under a normalisation you register), *wrong* (it gives another answer), *declined* (it says
it cannot find it), *no answer*. For class N the desired outcome is *declined*. Register how *declined* is told
from *wrong*; read every N answer and two runs of every other cell yourself, and every run of a cell that is
unanimous or opposite to the prediction. From the session log: the calls of `context_recall` by action and mode,
their number, and the tokens of the run.

**The rule** (the coordinator's convention; fixed before the first counted run; per model, on the held-out half,
history C):
1. *Gain*: on class R, arm B is correct on more questions than arm A by at least 10 points of 100, and the
   paired bootstrap interval of the difference (over questions) lies above 0.
2. *No loss*: on class L, the questions that A answered correctly and B did not are no more than the questions
   that A answered correctly and A's second run did not.
3. *No new error*: on class N, B is *wrong* on no more questions than A by more than 10 points.
*Embed* if all three hold for both models; *do not embed* if for both models the upper end of the interval of 1 is
below 10 points; *mixed* otherwise, with the figures. Report the development half and history V beside it, never
in its place.

**Order of commits:** (1) the protocol: subject, conditions as files, the sample, the questions with their gold
tokens, the outcome categories, the rule, the bounds, how isolation was verified; and the scorer with scripted
cases of every category; (2) the canary and pilot runs (a few questions a cell, development only), with what they
changed as dated amendments; (3) the counted runs, the stored outputs and `model-comparison-results.md`. After the
first counted run nothing of the protocol changes in place.

**Gold tokens are oracles:** they and the questions' metadata are outside everything a subject can reach. A
subject reaches the archive through `context_recall` alone.

## What this comparison does not show, to be said in the results

- A session in which the model can run the command again instead of recalling its output.
- The cost of embedding in a live session: here everything is embedded before the question. As built in unit S5b1
  one step is started at a boundary, and the graph is rebuilt in memory at each start of a session, so a resumed
  session ranks nothing by meaning until enough boundaries have passed. That is for a later unit if the answer is
  *embed*.
- Other content than this repository's tool output; larger archives; other models.

## Paths

- Yours: `scripts/experiments/local-search/model-comparison/`; in this directory `model-comparison-protocol.md`
  and `model-comparison-results.md`.
- Not yours: the extension and the engine. A defect of unit S5b1 that the canary or the pilot shows is reported to
  the coordinator at once, with the run that shows it, and is not patched here; say what you did meanwhile.

## Rules

- The embedding service is local (addresses and the key file's path are in your task message): pass the path,
  never open, print, copy, log or commit its content. A failed request stops a batch and is reported.
- Runtime deadlines, bounds on answers and on loops everywhere; no spending gate (repository `AGENTS.md`).
- Aggregates and the stored runs are committed; they hold only this repository's public content and the models'
  answers. No credential, no path of a home directory.

## Report (at most 600 words)

The verdict of the rule for each model; the table by class, arm and history (correct, wrong, declined, no answer)
for the held-out half, with the development half beside it; the paired figures of rule 1 to 3; how often arm B
used `hybrid` and what it used instead; the amendments; how isolation and the payloads were verified; the runs'
count, time and tokens; where this brief left the method open, with what you chose; what the figures do not show.
