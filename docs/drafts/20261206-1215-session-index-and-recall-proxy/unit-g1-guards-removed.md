# Unit G1: the guard for tool results is removed

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

Units R6 and R6b carried one rule of the Blabber extension into other extensions: a Blabber search result is
bound to the membership it was made under, and Blabber withholds it from the model once the session's
membership has changed. R6 marked `recall` answers that carry such a search (`details.forwarded`) and taught
Blabber's handler to withhold them whole; R6b marked Blabber's search results (`details.guarded`) and kept
both kinds out of the context archive. Two more units were to follow (the session index, the Chronicle
collector).

The owner asked what these guards are, was told (inbox Q498: the rule covers search results only, the text is
already with the provider and in the session file, every store in question is the owner's own, and no such
result exists on the host), and decided, in these words: "I guess we should drop all these fucking guards.
Bullshit." This unit takes out what R6 and R6b put in for the rule. Blabber stays a source of `recall`.

## What is fixed

1. **The context archive** (`nix/pkg/pi-extensions/ponygirls-context-archive/`) takes a tool result as it did
   before R6: `guardedResult`, `GUARDED_BEFORE_THE_MARKER`, their paragraphs of the README and their tests go.
   `git diff 3183d83e7^1 HEAD -- nix/pkg/pi-extensions/ponygirls-context-archive` then shows nothing of the
   rule; say what it still shows and whose change that is.
2. **Blabber** (`nix/pkg/pi-extensions/ponygirls-blabber/`): the handler's branch for results of other tools
   (`parseForwardedSearches` and what only it uses), the member `guarded` on a search's details, the two
   paragraphs of the README that state the contract and the forwarded shape, and `tests/forwarded.test.mjs`
   go. **Blabber's own rule for its own search results stays exactly as it is** ("Bound to the membership" in
   the README; `parseSearchMark`, `SEARCH_WITHHELD`, the handler's first branch): whether it goes too is not
   decided, and the coordinator tells you if it is. A repair that R6's review made to the handling of
   Blabber's own results (a result that cannot be parsed must not make the handler throw) stays; say which
   lines those are.
3. **Recall** (`nix/pkg/pi-extensions/ponygirls-recall/`): no `forwarded` anywhere (`source.ts`, `call.ts`,
   `tool.ts`, `answer.ts`, `blabber.ts`); the Blabber source's hits stand in the result's `details` as every
   other source's do; the README's paragraphs on the guard and the limit that an old answer is withheld whole
   after Blabber is disabled go. The Blabber source itself stays: its adapter, its availability rule
   (hidden: `unavailable`; enabled and not attached: `failed` with the tool's reason), its recorded fixtures
   and every test of it that is not a test of the guard.
4. **A model reads no change**: the text of every answer of `recall`, `blabber` and `context_recall` is the
   same bytes for the same inputs, and the three tools' descriptions and parameters are the same bytes. Show
   it by the landed tests that compare whole answers, not by a new mechanism.
5. **Old session files still read.** Results written while the guard existed carry `details.guarded` and
   `details.forwarded`. Nothing fails on them and nothing acts on them: one test with such a result through
   Blabber's handler (its own search result with the extra member is treated by its membership as before)
   and one through the archive's planner (taken as any result of its size).
6. **Subtraction only.** The diff removes, and joins what remains. No new setting, no replacement rule, no
   comment that tells the story of the removal. Tests of the guard go with it; no other test is removed or
   weakened, and a line of a landed test that R6 or R6b changed for the guard goes back to what it was.

## Paths and rules

- Yours: the three directories above and nothing else. Not yours: `ponygirls-session-index` (its unit of the
  guard is withdrawn separately), the documents of the campaign (briefs and results stay as history).
- The base of the unit is the main line commit that your task message names. Unit R3 adds a seventh source to
  `ponygirls-recall` at the same time (a new adapter module, an entry in `sources.ts`, tests): keep your edits
  of shared files of that extension to the lines of the guard, so that the two merge plainly.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push. No session of Pi in the
  owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-recall`, `ponygirls-blabber`, `ponygirls-context-archive`, `ponygirls-session-index`,
  `pi-providers-hm-eval`, `subagents-policy-shape`. The coordinator runs `scripts/verify blabber` on the merged
  tree.

## Report (at most 300 words)

The head commit; for each of the three extensions the lines of source removed and what stays that R6 or R6b
touched, with the reason; what the diff of point 1 still shows; how point 4 is shown; the two tests of point
5; the checks with exit codes and the case counts before and after; what you did not verify.
