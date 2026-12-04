# Context archive: which further content classes are worth archiving? Protocol

Written and committed before the first corpus run. Results go into a separate document; this file is not edited
after the run except by dated amendments at its end.

## Question

The shipped policy (`nix/pkg/pi-extensions/ponygirls-context-archive`, `bcf3ffee9`) replaces old successful
text-only tool results and large `bash.command` / `write.content` strings with recall pointers. Three further
classes were proposed. For each: how much more could the policy release at the moments it is under pressure, on
the owner's real sessions, and is that enough to justify the change?

| Class | Base variant | Full variant |
|---|---|---|
| E, `edit` call strings | E1: each `oldText` / `newText` string of 4,096+ characters | E2: in an `edit` call carrying 4,096+ characters of such strings in total, each string of 1,024+ characters |
| R, error results | R0: an error result no longer disqualifies its call group (its successful siblings and the call's inputs become eligible) | R1: R0, and a text-only error result of 4,096+ characters is itself archived |
| I, images | I0: a result with an image part no longer disqualifies its call group | I1: I0, and a result with an image part is itself archived (pointer instead of text and image) |

Everything else in the policy is unchanged in every variant: the protected suffix (6 assistant messages and
16,000 estimated tokens), exclusion of labelled, edited, already archived, aborted or incomplete groups, signed
calls, and `context_recall` results.

This is a census of token stock. It says nothing about what a model does with a pointer in place of the
original; the evidence for that is named under "Limits".

## Corpus and unit

- Corpus: every main-session file under `~/.pi/agent/sessions` on host `bigvm0` that contains at least one
  `ponygirls.context-archive` manifest (71 files, 6.96 GB, listed on 4 December 2026 19:58 UTC). A manifest shows
  that the extension was enabled in that session. Subagent sessions are not part of the corpus.
- Branch: the path from the file's last entry to its root (what Pi restores on resume).
- Segment: a maximal run of that path without a compaction entry.
- State: the end of a segment, that is the entry before a compaction, or the last entry of the file.
- Population P: the states whose segment shows that the shipped trigger fired, by either sign: (a) the segment
  contains at least one archive batch; or (b) the segment ends in a compaction and, at the state, Pi's context
  estimate is at least 70% of the context window that today's model catalogue gives for the last assistant
  message (states whose model has no catalogue entry qualify by (a) only).

One state per segment, so that a string that sits in context through many batches is counted once.

## Quantities

All in Pi's own estimate (`estimateTokens`: characters / 4, an image counted as 1,200 tokens), computed on the
projection Pi builds for the state (compaction-aware, latest context edit applied).

- `T`: Pi's context estimate at the state (`estimateProjectedContextTokens`).
- Baseline flow `F`: what the shipped policy has released and still could: the saving of the archive stubs that
  are active in the projection, plus the saving of an exhaustive shipped plan at the state (no watermark, batch
  minimum or target cap).
- `S(v)` for a variant `v`: the saving of an exhaustive plan under `v` minus that of the exhaustive shipped plan.
- Pooled gain `G(v) = sum of S(v) over P / sum of F over P`.
- Reach `R(v)`: the share of states in P with `S(v) >= 4,096` estimated tokens, the policy's own minimum batch.

Descriptive only, no decision attached: the composition of the old region by content category and tool, the
mass of other tools' large argument strings, result sizes, and images in user messages.

## Instrument

`scripts/experiments/archive-candidates/census.mjs`. The shipped planner is imported from the extension source
and run unchanged for the baseline. The variants run in a copy of its selection logic with switches.

Checks, all reported with their counts, none waived:

1. Scripted sessions with known sizes, one per variant and one per exclusion, including a compaction and an
   archive batch made by the shipped planner (`selftest`).
2. On every corpus state, the copy with all switches off selects exactly the targets and fields of the shipped
   planner.
3. For every archive batch found in the corpus, the targets of that batch are among the targets of an exhaustive
   shipped plan at the state before the batch. A miss means that the state was reconstructed differently from
   what the extension saw, or that an earlier version of the policy selected it.

A state at which the shipped planner refuses the branch (damaged archive evidence) is reported and left out.

## Decision rule

Thresholds are the assistant's convention, fixed here before the data is seen; the owner may strike them.

- A variant passes when `G(v) >= 10%` and `R(v) >= 25%`.
- Per class: the full variant is applied when it passes. The base variant is applied instead when it passes and
  the full variant adds fewer than 5 percentage points of `G` over it. Otherwise the class is not applied.
- Reasons for the bars: below a tenth of what the policy already moves, a class is within the error of a
  characters / 4 estimate and does not repay a new manifest shape and its review; a class that reaches fewer than
  a quarter of the pressure states is carried by a few sessions.

Applying a class means: implementation in the extension with tests, the extension's flake check, an independent
review, and a rerun of this census with the shipped planner replaced by the changed one, whose gain must match
the copy's prediction.

## Limits

- Stock, not outcome: no claim about compaction delay, cost, or task success.
- Estimated tokens, not provider tokens. An image's real cost depends on provider and size.
- The context window comes from today's catalogue, not from the session's time (used in (b) only).
- One owner's sessions; the mix of tools and models is theirs.
- Behaviour with a pointer in place of the original: for failing test logs, `docs/drafts/20261121-1144-context-archive-brief.md`
  (stock pointer against full log: 13 of 18 repairs each, three models, logs delivered as successful results).
  For `edit` strings the mechanism is the one already shipped for `bash.command` and `write.content`. For images
  there is none: recall as an image does not exist yet.

## Amendment 1, 4 December 2026 20:17 UTC, after the first corpus run

Observation. The first run (instrument at `bfd15da3e`, 71 files, 723 states, 489 in P) is complete and decides
the three classes; its numbers are the ones reported for them. No variant passes. The descriptive tables show
where the old region's mass is instead: successful results below the 4,096-character minimum (19% of the old
region, most of it in results of 1,024 to 4,095 characters) and tool-call arguments (26%, mostly `bash` commands
below the minimum).

Addition, exploratory, with no decision rule and no change to the three decisions: two variants that keep the
shipped classes and lower only their payload minimum, `P2048` and `P1024` (successful text-only results and
`bash.command` / `write.content` strings of at least 2,048 or 1,024 characters), and a size table of unedited
`bash.command` and `write.content` strings. One scripted case with known sizes covers them.

Batches. The corpus is run again with the amended instrument. For the seven pre-registered variants, every state
of the second run must equal the first run's (`T`, `F`, `S`, target counts); a difference is reported as an
instrument defect, and the first run stays the reported one.

Not measured by either run: what a lower minimum does to the number of batches, to the provider's cached prefix
or to how often a model has to recall. The exploratory numbers are stock only.

## Amendment 2, 4 December 2026 20:23 UTC, while the second run was finishing

Observation. Nine of the 71 files belong to sessions that are still running. They grew between the two runs
(8.5 MB together), so their last state in the second run is not the state the first run saw. The check of
amendment 1 cannot tell that from an instrument defect. The protocol fixed the list of files, not their content.

Fix. The corpus of the first run is rebuilt as a snapshot: each file cut to the size the first run recorded for
it. Session files are append-only; all 71 cuts end at a line end and add up to the first run's 6,963,996,893
bytes. The amended instrument is run on the snapshot (third run), and the check of amendment 1 is applied to
that run, together with the number of entries per file. The exploratory numbers are reported from the third run.

Batches. First run: live files, read from 20:03 UTC; it decides the three classes. Second run: live files,
read from 20:18 UTC; kept, labelled as hit by corpus drift, and reported only for what differs. Third run:
snapshot of the first run's content.

## Correction to amendment 2, 4 December 2026 20:36 UTC

The nine files had grown by 6.8 MB when the second run read them and by 8.5 MB when the snapshot was cut;
amendment 2 gave the second figure for the first. Outcome of its check: the third run equals the first in every
value the first run wrote, in all 71 files and 723 states.
