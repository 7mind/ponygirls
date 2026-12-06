# Unit S5a2: the semantic check again, with the corrected hybrid and with questions as a model asks them

Read first: `campaign.md` in this directory; your own `semantic-check-protocol.md` and `semantic-check-results.md`;
`unit-e1-engine-follow-ups.md` (what changes in the engine: `anyWords`, and `hybrid` taking its word leg from it).

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there, in the order below; do not push.

## Why

The first check was undecided (46 of 100), and it found that `hybrid` was `semantic` for every question, because
its word leg needed every word of the query in one chunk. The owner decided (inbox Q476, "do both 2 and 3"): the
word leg is corrected and the check is run again on new held-out questions; and the experiment's second stage (a
hybrid mode of the archive, a comparison of models) is built in any case. So this run gates nothing. It says what
the corrected hybrid is worth as a ranking, on questions nobody has ranked.

Your results named what the first run could not show: "questions as a model would ask them" (the word rule forbade
every content word of the passage, which no model's question from memory obeys). This run measures those too.

## What is fixed

- **Corpus and engine.** The corpus of the first check, unchanged (its commands and digests). The engine as built
  from your worktree after the merge that brings unit E1. The service, its addresses and the key file as before;
  record the manifest id of the run.
- **Targets.** 200 new targets by your sampler with a new seed, none of them a chunk or a document that was a
  target of the first check; the same quotas by kind, split in two sets of 100 by the seeded rule.
- **Set P (paraphrase), 100 questions**, under the first check's word rule, as before.
- **Set R (recall), 100 questions**: what a model would ask when it remembers what a result was about and not its
  wording. One sentence, natural, from the passage's content; no word rule in either direction; no instruction to
  use or to avoid the passage's words. Write them before you look at any ranking, and say in the record how many
  words of five letters or more each shares with its target chunk (the distribution).
- **Arms**, for each set, at the level of the document and of the chunk, recall at 1, 5 and 10 with the bootstrap
  interval of the first check: `words` (every word; the first check's control), `anyWords` (the new ranking by any
  word), `semantic`, `hybrid` (now with the `anyWords` leg). And, as a repeat that costs nothing: `hybrid` on the
  100 held-out questions of the first check, beside its old figure.
- **Paired figures**, per set: how many questions `hybrid` has on the first page that `semantic` has not, and the
  reverse; the same for `hybrid` against `anyWords`. These are what a join is for.
- **Controls** as before (chance; quoting questions; the graph against the exact ranking), with their bounds.
- **The rule of the first check** is applied to set P for comparability and its verdict reported; it decides
  nothing now.
- **Order of commits:** (1) an addendum to the protocol with everything above that is yours to fix (the seed, the
  targets, the instruction for set R as you word it for yourself, the figures and their definitions), and the 200
  targets; (2) the 200 questions, before any ranking; (3) the runs, traces and a results document
  `semantic-check-2-results.md`. Nothing of (1) or (2) changes after the first ranking; what you would do
  differently goes into the results as an observation.
- **Wait for the engine.** Parts (1) and (2) need no engine and no service: do them now. Start no ranking before
  the coordinator's message that names the merge commit of unit E1; merge it, build the engine from the worktree,
  then run.

## Rules

As in the first check: only this repository's own content is read or embedded; the key file's path is passed,
its content never opened, printed or committed; every loop has a bound and every request a deadline; a failed
request stops the run and is reported; traces hold ranks and scores, no text of a chunk beyond what the first
check's traces hold.

## Report (at most 500 words)

The commits in order; the table of the four arms for both sets (recall at 10, document and chunk, with intervals);
the paired figures; the repeat on the old questions; the controls; the manifest id; the distribution of shared
words in set R; what the corrected hybrid adds over `semantic` and over `anyWords`, in one plain sentence each;
where this brief left the method open, with what you chose; and what the figures do not show.
