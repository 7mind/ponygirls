# Context archive: replay of the 71 sessions at a lower size minimum and a higher batch cap. Protocol

Written and committed before the first run of a policy other than the shipped one. Results go into a separate
document; this file is changed after that only by dated amendments at its end.

## Question

The census ([results](20261204-2030-archive-candidates-results.md)) found the remaining stock below the
4,096-character minimum of the classes the archive already takes: 19.6% more release at 2,048 characters, 28.8%
at 1,024. It could not say what that costs. The owner's instruction (4 December 2026): replay the same 71
sessions offline with the size minimum at 2,048 and 1,024 characters and the batch cap at 16 and higher; report
batches, release per batch and compactions deferred; decide on a behaviour pilot from that. The extension stays
unchanged meanwhile.

## Grid

Size minimum (`minPayloadChars`) 4,096, 2,048, 1,024 by batch cap (`maxTargets`) 16, 32, 64, 256: twelve cells.
4,096 / 16 is the shipped policy. Everything else in the policy is as shipped. Every comparison is with the
replay of the shipped cell, not with the sessions themselves, so that both sides pass through the same model.

## Corpus

The 71 session files of the census, each cut to the size the census's first run recorded for it (6,963,996,893
bytes together), final branch. They hold 249,048 requests, 9,027 archive batches and 653 compactions.

## Method

`scripts/experiments/archive-candidates/replay.mjs`. The planner of the extension (`src/archive.ts` at
`bcf3ffee9`) runs unchanged; only the two numbers of its policy object vary. Pi's own functions build the
context, estimate it and prepare a compaction (Pi 1.7.0).

1. **Stream.** A session's final branch, entry by entry, without the archive's own manifests and edits. Each
   cell gets its own branch.
2. **The extension.** At every turn that completed, from the session's first real batch on, the planner is
   asked with what Pi's context-usage function gives for that branch: the last provider figure plus what
   followed it, or the character estimate once an edit is later than that figure.
3. **Pi's compaction.** Before every request Pi compares its estimate of the branch with the compaction level.
   Above it, the branch is compacted: Pi's `prepareCompaction` decides where to cut, the prompt checkpoint is
   the branch's current prompt, and the summary has the length of the session's real summary nearest in time. A
   request that the model below puts beyond the window is compacted first, as after a provider's refusal. A
   compaction of the session that was not the threshold's (manual, or below the level) is applied to every cell.
4. **The provider's count.** What a provider would count for a request in a cell's branch is the session's real
   figure for that request, changed by what the branch and the session hold differently: content one of them
   archived and the other did not, by class and by that class's tokens per estimated token; content one of them
   compacted away; thinking that a batch or a compaction took out of one count and not the other. Never below
   0.9 of the character estimate of what the branch holds.
5. **Limits in force.** The context window and the compaction level are not recorded in a session. They are
   read from it per stretch: the window from the usage at which the archive fired (70% of the window) and at
   which Pi compacted (window less 100,000); a level Pi demonstrably tolerated above that (it pauses automatic
   compaction after a failed attempt) is taken as the level for later compactions in that stretch.
6. **Later behaviour.** What the model did after a moment is the session's own record. A compaction that a cell
   does not need leaves the cell with the full history where the session went on from a summary; the turns that
   follow are still the session's.

## What the calibration showed before any variant was run

Between two requests the provider's count grows by what arrived. A regression of that change on what arrived
(by kind), on what a batch released and on the thinking produced since the previous batch or compaction gives,
per model, from 248,000 pairs of requests:

| Model | Batches | Tokens per estimated token: large results arriving | the same, released by a batch | Share of live thinking that leaves the count at a batch |
|---|---:|---:|---:|---:|
| Claude Fable 5.2 (gateway) | 4,095 | 1.68 | 1.69 | 0.76 |
| Claude Fable 5.2 (direct) | 133 | 1.76 | 1.87 | 0.55 |
| Claude Opus 5.5 | 54 | 1.82 | 1.89 | 0.10 |
| GPT-6.2 Sol | 2,903 | 0.96 | 0.96 | 0.58 |
| GPT-6.1 Sol | 1,142 | 0.99 | 1.03 | 0.00 |
| GPT-6 Astra | 646 | 1.01 | 1.05 | 0.00 |

Without the thinking term a batch seemed to free 2.74 tokens per estimated token on Claude Fable 5.2, far more
than the same content had cost on arrival; with it, release equals arrival, and the fit at batches improves
from an error of 21,000 tokens to 11,000 (GPT-6.2 Sol: 4,600 to 1,900). On Claude Fable 5.2 and GPT-6.2 Sol a
batch therefore takes most of the reasoning produced since the previous batch out of what the provider counts:
on Claude 0.76 of the 24,000 tokens alive at an average batch, which is 43% of that batch's effect. Both providers document that preserved
reasoning is bound to the history before it and dropped when that history is edited
([Anthropic](https://platform.claude.com/docs/en/build-with-claude/preserved-thinking/prefix-checks),
[OpenAI](https://developers.openai.com/api/docs/guides/keep-prefix-unchanged)); GPT-6.1 Sol and GPT-6 Astra
predate that and show none of it. The replay models it: thinking counts from its response until the next batch
of that branch, when the model's share of it leaves; all of it leaves at a compaction.

This is itself a result for the question: every batch is an event at which the model loses its own recent
reasoning, so the number of batches is a cost and not only a count.

## Checks before the grid

1. Scripted sessions (`selftest`): an emulation of Pi with the extension, through Pi's session manager over the
   whole branch, plays a scripted stream under a policy against a provider of the form in 4. The replay, given
   only the session produced under one policy, must give for every other policy what the emulation gives: the
   usage of every request, every batch with its release and re-read, every compaction. 22 policy runs over
   three sessions. 46 defects planted in the replay: 44 fail a case. The two that do not: usage counted as
   unknown right after a compaction (the estimate is then far below the trigger either way), and the number of
   tokens a compaction keeps (a setting both sides share; check 2 tests it on the real sessions).
2. The real stream, teacher-forced (`verify`): at every completed turn the shipped planner with the inferred
   window must produce the session's batch or none; at every compaction Pi's estimate must equal the recorded
   `tokensBefore` and Pi's preparation must cut where the session's compaction cut.
3. The shipped cell, free-running, against the sessions: batches, entries, release and compactions. Reported as
   it comes out; nothing is tuned to it.

## Measures per cell

Sums over the 71 sessions, and separately by context window, because with a 272,000 window the archive never
fires (its trigger lies above the compaction level).

- Batches; entries and released estimated tokens per batch (mean, median); batches that filled the cap.
- Compactions: made where the session made one, not needed there (deferred), made at another request, forced
  by overflow, given; the total, and the difference from the shipped cell.
- Re-read: estimated tokens from the first entry a batch changed to the end of the context, over all batches
  (what a prefix cache cannot serve at the next request), plus the context summarized and the context left
  after each compaction.
- Thinking a batch took out of the count, in provider tokens, and the live thinking an average request carries.
- Context per request (provider tokens, mean); requests above 95% of the window; how often the floor of point 4
  of the method applied.

## Decision rule

The assistant's convention, fixed here; the owner may strike it. A cell is a candidate for a behaviour pilot
when, against the replayed shipped cell, over the sessions with a window of 500,000 or more:

1. it makes at least 10% fewer compactions (all kinds), and
2. its re-read volume is no larger, and
3. it has no more batches, and
4. it has no more overflow compactions and no more requests above 95% of the window.

Why: a compaction is the loss the archive exists to put off, so a cell has to put off a visible share of them;
a batch costs an uncached read of nearly the whole context and, on current models, the reasoning since the
previous batch, so a cell may not buy its compactions with more of either. Among candidates the one with the
fewest compactions is recommended, then the one with the fewest batches. If no cell qualifies, no pilot is
recommended on these numbers, and the nearest miss is named with what it fails.

Sensitivity, for the shipped cell and the cells that pass or come nearest: the density of results below 4,096
characters at 0.75 and 1.25 of the calibrated value, and no thinking leaving at a batch. A recommendation that
does not survive all three is reported as depending on the model.

## Limits

- A replay is a counterfactual. What the sessions' models would have done with other contexts is not known;
  the turns after a divergence are the session's.
- The provider's count is modelled, linear in what the two branches hold differently. The length of a summary
  in a compaction the session never made is borrowed.
- Windows and levels are inferred. Before a session's first batch the extension is taken to be off.
- Estimated tokens are characters / 4 as Pi counts them; provider tokens only where stated.
- One owner, one host, six weeks.
- Stock and flow, not behaviour: nothing here says how a model works with more pointers. That is what the
  pilot would have to show.

## Amendment 1, 4 December 2026 23:20 UTC, after the first grid run

Observation. The first grid run (instrument `43d7f8bee`; 852 runs, none failed) is complete. Checks 1 and 2
hold: on the real stream the shipped planner reproduces 9,027 of 9,027 batches entry for entry and plans one
batch the session did not make; Pi's estimate equals `tokensBefore` and Pi's preparation cuts where the session
cut at 653 of 653 compactions. Check 3 does not hold exactly: the shipped cell, free-running, makes 9,031
batches where the sessions made 9,027, and 16 of the 653 compactions at another request than the session. Cause:
the floor of point 4 applied to 320 requests of the shipped cell. Those are requests whose real provider figure
is itself below 0.9 of Pi's character estimate; the floor rewrote real figures.

Fix. The floor is 0.9 of the character estimate, or the share that the session's own figure for that request
has of the session's own context where that is lower. A branch that holds what the session held is then never
changed by it.

Additions to what is reported, with no change to the replay: the release of every batch (for a median), and
overflow compactions, requests above 95% of the window and compactions at another request counted separately
inside the stretches in which the session itself ran more than 6,000 tokens above its compaction level. Six
sessions have such a stretch; Pi was not compacting there.

Batches. Grid 1 is kept and labelled as hit by the floor defect; its verdict by the rule is reported beside the
second's. Grid 2 is the amended instrument on the same corpus and the same twelve cells; the rule is applied to
grid 2.

Sensitivity cells, chosen from grid 1 as the protocol says (nearest to passing): 2,048 / 256, 1,024 / 256 and
2,048 / 64, and 4,096 / 256 for the effect of the cap alone. The shipped cell is the same under all three
settings, because its branch holds what the session held.

An observation on the rule itself, from grid 1: criterion 4 compares a cell's overflow compactions with the
shipped cell's, and the shipped cell has none by construction, because an overflow recovery of the session is
a compaction given to every cell. The criterion stays as registered; the results give its counts and where
they fall.

## Amendment 2, 5 December 2026 00:15 UTC, after the second grid run

Observations.

1. Grid 2 (instrument `82fdb5c3d`, 852 runs, none failed) equals grid 1 in every figure of the decision. The
   diagnosis of amendment 1 was wrong: the floor was not why the shipped cell differs from the sessions. The
   shipped cell equals the sessions in 70 of 71. In the remaining one the planner plans a batch of two entries
   at a turn where the session made none (a request that failed follows); from there that branch compacts 1
   to 26 requests earlier than the session at 16 compactions and is in step again from the 17th. The floor fix
   stays: it is right, and it lowered the requests it touches in the shipped cell from 320 to 91.
2. A defect of the method, point 4. The count of a request was derived, at every request, from the session's
   real figure for that request plus the difference between the two contexts times a density. That is exact
   while both hold nearly the same. When the session has just compacted and the branch has not, the difference
   is the whole context, and a density that is 10 to 15% off the context's real ratio moves the count by a
   tenth of the window between two requests. All 14 compactions by overflow that were examined (cells 4,096 /
   256, 2,048 / 256 and 1,024 / 256 in 12 sessions) are this: Pi's estimate, from the previous count, 0.2 to 12%
   below the level; the session's figure 76,000 to 218,000 because it had compacted one request earlier; the
   new count 101 to 124% of the window. The direction differs by model, so the compaction counts of grids 1
   and 2 are not to be used either.
3. "Requests a deferred compaction waited" is no measure of deferral: it also counts the wait of a branch that
   compacted a few requests before the session.

Fix to the method. The count is carried forward from the branch's own previous request: by the change the
session's real figure shows between the same two requests, with what the session's batch took out of it put
back and what the branch's batch takes out removed. Where the session compacted between the two requests and
the branch did not, the change is what arrived in that one interval, by its density. After a compaction of the
branch the count starts from a real figure of the session for a context just compacted: the session's own
request where both compacted at the same point, else the session's first request after the compaction whose
summary the branch borrowed. The density now only bridges one interval or the difference between two contexts
just compacted. While a branch and the session have the same compactions the old and the new method give the
same number.

Checks added. The scripted provider counts a request's own response, as real providers do, and the replay still
equals the emulation at every request (22 policy runs). With the density a quarter off, the replay's counts must
stay near the emulation's: median within 0.5% of the window, fewer than a quarter of the requests more than 5%
apart, compactions within one (9 runs). The old method fails that (median up to 7.3% apart, 1 compaction
against 4). 56 defects planted in the replay: 55 fail a case; the one that does not is the unknown usage right
after a compaction, as before.

Reported instead of the wait: requests per compaction, by window.

Batches. Grids 1 and 2 are kept and labelled as hit by defect 2; their batch counts under the shipped cap and
their verdicts are reported beside the third's. Grid 3 is the amended instrument on the same corpus and the
same twelve cells, with the same sensitivity settings on the same four cells; the rule is applied to grid 3.

## Amendment 3, 5 December 2026 01:07 UTC, after the third grid run

Correction to amendment 2. The overflow diagnosis was read while it was still running. Complete, for the cells
4,096 / 256, 2,048 / 256 and 1,024 / 256 of grid 2: 24 overflow compactions in 13 sessions, not 14 in 12. At 22
of them the session had compacted just before (its own figure 72,000 to 218,000) and the branch had not; Pi's
estimate was 76 to 100% of the level and the new count 101 to 130% of the window. The other two lie in
stretches of one session in which the session itself ran above its level.

Grid 3 (instrument `a79f28cab`, run from a frozen copy of that file; 852 runs, none failed) with the three
registered sensitivity settings on the four cells and on the shipped cell. Outcome by the rule: no cell is a
candidate. The results document gives the figures.

Added after grid 3 was read, and reported as such: a fourth sensitivity setting, the share of reasoning that
leaves at a batch at 1.3 of its calibrated value (capped at 1), because the calibrated share is an average and
the direction of its error is not known.

Instrument after the run: the report gained requests per compaction, the way each count was arrived at and
this sensitivity table; in the replay itself a compaction that Pi's preparation refuses now leaves the branch
going on across the session's compaction. No compaction was refused in any run, and on 30 sessions by 3 cells
the instrument as merged gives grid 3's outputs byte for byte.

## Amendment 4, 5 December 2026 01:56 UTC, after an independent reading of the results

One reader, with the results, this protocol, the machine reports and the instrument, one pass. No figure
differed from its source. One statement went beyond its evidence and is corrected (that nothing in the replay
spoke against a cap of 64: by the fourth criterion that cell has 35 requests above 95% of the window against
23). Eleven further findings did not block; those that concern this protocol:

- Correction to amendment 3. The shipped cell was rerun under the two reasoning settings and with every factor
  at 1.25, not under the two settings for the density of results below 4,096 characters. Those cannot change a
  cell at the shipped minimum, which never archives such results; the rows of 4,096 / 256 are identical under
  them.
- The rule as applied. The protocol words all four criteria "over the sessions with a window of 500,000 or
  more". Compactions and overflow compactions are counted so; batches, re-read and requests above 95% are over
  all windows. With a 272,000 window no batch is made in any cell (the trigger, 190,400, lies above the highest
  level reached there, 182,389) and every cell has the same 213 compactions, so batches and requests above 95%
  are the same either way and the re-read of every cell holds the same addend. No verdict can depend on it; the
  re-read percentages are slightly smaller than over the larger windows alone.
- The registered setting "no thinking leaving at a batch". Since amendment 2 a cell's count is carried by the
  session's real changes, which hold what the session's own batches took of reasoning. With the term off that
  stays in every cell's count on the session's schedule; only a cell's own batches free content alone. The
  setting is reported as "reasoning term off" with that meaning. Under it 2,048 / 256 qualifies; the results
  report its verdict as depending on the model, as this protocol requires.
- Amendment 2 promised the batch counts under the shipped cap and the verdicts of grids 1 and 2 beside the
  third's, and requests per compaction by window. They were missing from the first version of the results and
  are in it now.

Added after the reading: 4,096 / 64 under the two reasoning settings (142 runs with the frozen instrument
`a79f28cab`, none failed), because the recommendation names that cell and only 4,096 / 256 had been run.
