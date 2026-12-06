# Unit R6b: a tool's own guarded results are not archived

**For:** one agent, as one task. **Rules:** `../20261205-1815-local-search-engine/campaign.md` binds this unit; the
reviewers' common rules are `review-rules.md` in this directory.

## Why

Unit R6 made the context archive leave a result in the context when it carries text under another tool's guard
(`details.forwarded` is a non-empty array). Its review found an older gap that R6 did not close: a search result
of the tool `blabber` itself of 4,096 characters or more is a candidate of the archive like any other result. Once
archived, `context_recall` and `recall` find its text after Blabber is disabled or in another room, where
Blabber's own handler would withhold the result. The owner decided on 6 December 2026 (inbox Q493, the option
quoted in full): "Close it now, in the same unit (option 1).", where option 1 read: "Blabber marks its search
results as guarded in the same general way, and the archive skips them; results written before the change are
recognised by Blabber's existing mark."

## The outcome

**A search result of `blabber` is never moved into the context archive, whether this version wrote it or an
earlier one, and the rule by which the archive knows is general.** Nothing else changes: what Blabber's handler
withholds, what its tool answers, and what the archive does with every other result.

## What is fixed

1. **One contract, stated in both READMEs in the same words** (beside the one of R6): a tool result whose
   `details.guarded` is `true` holds text that its tool's extension may withhold from a provider; a result whose
   `details.forwarded` is a non-empty array holds such text of other tools. Whoever copies a tool result out of
   the context to a place where that extension cannot withhold it leaves both kinds where they are.
2. **Blabber** sets `guarded: true` in the details of every result that its handler guards (a search), and of no
   other. Its handler, `parseSearchMark` and what a provider receives do not change: the new member is ignored by
   them, and a result of an earlier version, which lacks it, is guarded as before.
3. **The archive** does not take a result whose details have `guarded: true`, by the same condition and in the
   same place as R6's. For results that an earlier version of Blabber wrote, one named, dated rule of
   compatibility beside it: a result of the tool `blabber` whose details say `action: "search"` counts as
   guarded. That is the only place where the archive names another extension's tool; a comment says why and when
   it may go (when no session file written before this unit is resumed any more).
4. **`recall`**: a hit of a guarded source is already marked through `forwarded`; nothing changes there. Say in
   one sentence of its README that the two markers are one contract.
5. **What is not done**: text already archived in existing sessions stays in those archives; compaction
   summaries and the Historian's capture are as they were (the table of R6's report). The READMEs say so where
   they list what cannot be taken back.

## Tests (each fails without what it guards)

- Blabber: a search's result has `guarded: true` and no other action's result has it; the landed tests of the
  handler pass unchanged, also with a result that lacks the member.
- Archive: a `blabber` search result above the threshold is no candidate, with the member (this version) and
  without it (an earlier version: recognised by the tool's name and the action); the same content under another
  tool's name without a marker is a candidate; a result of `blabber` with another action is a candidate as
  before; R6's test of `forwarded` passes unchanged.
- End to end, in the suite that has both extensions and the archive: a long direct search result, aged past the
  boundary, Blabber disabled: `context_recall find` and `recall` with the source `archive` find nothing of it.
- The planner's selection is otherwise unchanged: the archive's landed tests pass unchanged (list every existing
  test line that changes; none is expected).

## Paths

`nix/pkg/pi-extensions/ponygirls-blabber/` (the one member, tests, README), `ponygirls-context-archive/` (the
condition in `src/archive.ts`, a test, README), `ponygirls-recall/` (README; a test if the end-to-end case lives
there). Nothing else.

## Rules

Edit over rewrite; the code's style; no new dependency; no option. A fixture account for every session of Pi,
never the owner's agent directory. Checks on the committed tree, all exit 0: the bundle, `ponygirls-blabber`,
`ponygirls-context-archive`, `ponygirls-recall`, `pi-providers-hm-eval`, `subagents-policy-shape`, and
`scripts/verify blabber` (report it as the repository's rule says). Checkpoints; no push.

## Report (at most 250 words)

The head commit; the lines of source changed in each extension; the condition of the archive, quoted; the tests
and how you know each fails without its change; existing test lines changed; the checks and the verify target;
what you did not verify.
