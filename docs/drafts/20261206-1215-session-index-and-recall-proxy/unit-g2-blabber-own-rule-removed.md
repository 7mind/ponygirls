# Unit G2: Blabber no longer withholds its own old search results

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

Since its search review of 28 November the Blabber extension (`nix/pkg/pi-extensions/ponygirls-blabber/`) has
bound a search result to the membership it was made under: once the session is attached to another account,
room or endpoint, or Blabber is switched off for it, the `context` handler replaces the text of the old
result by a line that says it is withheld (the README's "Bound to the membership"). The owner dropped the
guards built on that rule ("I guess we should drop all these fucking guards. Bullshit."; unit G1 removed
them from recall, the archive and Blabber's handling of other tools' results) and, asked whether the rule
itself goes too, answered: "Yes: remove Blabber's own rule too, as a small unit after G1." (inbox Q499).

## What is fixed

1. **The handler leaves tool results alone.** A result of `blabber` reaches the model as it stands in the
   session, whatever the session's membership is now and whether Blabber is on or off for it. The branch of
   the `context` handler that replaced a search's text goes, with `SEARCH_WITHHELD` and the count it kept.
2. **What stays in the handler**: notices never reach a model, and delivered batches reach it only while
   the session is enabled and under their account. That is how the switch works, not the rule that goes;
   it is the same bytes as before, and its tests are untouched.
3. **A search whose membership changes while it runs** still fails with `SEARCH_DROPPED`: that is outside the
   owner's answer and stays as it is.
4. **The mark.** A search's details record the membership (`v`, `endpoint`, `owner`, `room`) for the handler
   (`searchMark`, `SearchMark`, `parseSearchMark`). Where nothing else reads them after this unit they go as
   well; where something does (say what), they stay. A result written with the mark, or with the members
   `guarded` or `forwarded` of the removed guard, is read without a failure and without effect.
5. **The words.** The README's "Bound to the membership" loses what is no longer true and keeps the sentence
   on a search that fails while the membership changes; no sentence tells the story of the removal. The
   tool's description, guidelines and parameters are the same bytes.
6. **Tests.** The tests of the withholding go. One case in the handler's existing tests stands for the unit:
   after a change of room, of account, and with Blabber switched off, an earlier search result is among the
   messages sent, unchanged, while a delivered batch of the other account is still left out. No other test is
   removed or weakened.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-blabber/`. Not yours: anything else.
- The base of the unit is the main line commit that your task message names (it holds unit G1).
- Subtraction only: no new setting, no replacement rule.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push. No session of Pi in the
  owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-blabber`, `ponygirls-recall`, `pi-providers-hm-eval`, `subagents-policy-shape`. The coordinator
  runs `scripts/verify blabber` on the merged tree.

## Report (at most 200 words)

The head commit; the lines of source removed; what stays of the handler and why; whether the mark went and
what read it; the one case of point 6 and how you know it fails with the rule in place; the checks with exit
codes and the case counts before and after; what you did not verify.
