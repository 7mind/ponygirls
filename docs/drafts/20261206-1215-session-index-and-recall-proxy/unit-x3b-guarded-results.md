# Unit X3b: the session index leaves guarded tool results alone

## Amendment of 6 December 2026, 21:35 UTC: the guard is withdrawn, the count's clause stays

The owner decided to drop the guards (inbox Q498: "I guess we should drop all these fucking guards.
Bullshit."). Of this brief only the third point of "What is fixed" remains, with the fifth as its bound:

- **Stays**: a count that includes the asking session says so (`Found.ownAmong`, `Listed.ownAmong`, the clause
  of `src/answer-text.ts`), in `find` and in `list`, on every page and where a count is "at least"; its tests,
  in a test file named for what they test; its lines of the README. Every answer without the asking session
  among its matches is the same bytes as on the base.
- **Goes**, with its tests and its paragraphs of the README: `src/guarded.ts`; the change of `src/parts.ts`
  and the member `withheld` (of `EntryRead` and of `EntryShown`) with its line in `read` and its two
  constants; `./guarded.ts` in `OWN_RULE_SOURCES` (the identity of an index's texts is the base's again); the
  line of `find` that leaves an index that is not built unsearched; the reproduction.
- **The check of it**: `git diff <base> HEAD -- nix/pkg/pi-extensions/ponygirls-session-index/src` shows the
  clause's lines and no other; the identity of the texts equals the base's (a test that exists, or one line
  of your report with both digests).
- The report: the head commit, the lines of source that remain, the texts a model reads, the checks with exit
  codes and the case count, what you did not verify. At most 150 words.

What follows is the brief as it was written, kept as the record of what was built and withdrawn.

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory and
`docs/drafts/20261205-1815-local-search-engine/campaign.md` first: their rules bind the unit.

## Why

Units R6 and R6b made a contract, stated in the READMEs of `ponygirls-blabber`, `ponygirls-context-archive` and
`ponygirls-recall`: a tool result whose `details.guarded` is `true` holds text that its tool's extension may
withhold from a provider, and a result whose `details.forwarded` is a non-empty list holds such text of other
tools. In the Blabber README's words, whoever copies tool results out of the context to a place where that
handler cannot withhold them leaves such a result where it is. The owner decided both halves (inbox Q491:
"Bring it in by changing the Blabber extension's guard to cover forwarded results"; Q493: "Close it now, in the
same unit").

The session index is such a place, and it was built without the rule (found by the coordinator by reading, not
reproduced: `src/parts.ts` makes a part of every tool result's text and never looks at `details`). It reads
tool results from session files into an index, and `session_recall` hands them out again in excerpts and in
`read`, after Blabber is disabled or the room changed. The tool is off by default and no index of the owner's
exists yet, so nothing has been exposed; the coordinator does not recommend switching the tool on before this
unit lands.

One smaller thing of the same place comes with it, written down by the canary of the tool
(`session-recall-canary-results.md`, section 9): a count of matching sessions includes the asking session and
says so only on the hit, not on the line of the count.

## What is fixed

1. **Reproduce first.** A test on the base that fails: a session file with a `blabber` search result marked
   `guarded: true`; after a worker pass, `session_recall find` for a phrase of that result returns it, and
   `read` shows it. Confirm from Pi's session format and from a real session of the test support that a tool
   result's `details` are in the session file as the tool gave them; if they are not, stop and report: the rule
   below cannot be applied from the file then.
2. **One rule, in one function, used by indexing and by reading back.** A tool result's text is no part where
   its `details.guarded === true`, or its `details.forwarded` is a non-empty array, or (compatibility, dated,
   the same rule and reason as `GUARDED_BEFORE_THE_MARKER` in `ponygirls-context-archive/src/archive.ts`) it is
   a result of the tool `blabber` with `details.action === "search"`. Such text is in neither index, in no
   excerpt, in no count of text by kind, and `read` shows one line in its place that names the tool and says
   that its result is withheld because the tool guards its text; never the text. The tool call beside it (its
   arguments) is a part as before. Details of any other shape change nothing and never make the reader throw.
   The session index imports nothing of the other extensions: the rule is restated in its README in the
   contract's words, with the places that state it elsewhere.
3. **A count that includes the asking session says so**: where the session that asks is among the sessions
   that match, the line of the count has the clause "this session among them" (or words as short), in `find`
   and in `list`. The hit's own mark stays.
4. **An index built before this unit is built again.** The catalogue records the identity of what makes a
   part's text (`setTexts`) and a worker of another identity retires every file: the rule of 2 is part of
   that identity. Test: an index built by the base's code holds the guarded phrase; after one pass of this
   unit's worker the phrase is found nowhere, and no answer in between claims the index is whole.
5. **Nothing else changes**: every answer of the landed tests that has no guarded result and no asking
   session among its matches is the same bytes. The results of `session_recall` itself and of `recall` without
   forwarded text stay indexed as any tool result (whether search results should be indexed at all is an open
   question, not this unit's).

## Tests

Each fails without what it guards: say how you know for 2, 3 and 4.
- The reproduction of 1, now passing; with it a `recall` result with `forwarded` naming `blabber`, an
  earlier-form `blabber` search result, a `blabber` result of another action (indexed as before), another
  tool's result with `guarded: true` (left out), and details that are null, an array, a string, or have
  `guarded` and `forwarded` of other types (indexed as before, nothing thrown). For each: `find` by words and
  by an exact text, in both scopes; `read` at its position; the catalogue's counts.
- The scan that the exactness tests compare the index with applies the rule by its own code, not by calling
  the function under test.
- 3 and 4 as stated. For 3 a session whose own prompt holds the words, asked from that session and from
  another one.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-session-index/`. Not yours: any other extension.
- The base of the unit is the main line commit that your task message names. Do not merge the main
  checkout's local `main` if it has moved beyond what is published (`git fetch` and `origin/main` tell): your
  unit stands on published commits.
- Corrections subtract; no new setting, no option. A checkpoint commit at least every fifteen minutes; every
  run bounded; no push. No session of Pi in the owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-session-index`, `ponygirls-pi-search`, `ponygirls-recall`, `ponygirls-context-archive`,
  `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 350 words)

The head commit; the reproduction on the base; for each of 2 to 4 what changed (lines of source), its test,
and how you know the test fails without the change; whether a session file keeps a tool result's `details`
(the place that shows it); the new lines a model reads, in full (the withheld line of `read`, the count's
clause); the checks with exit codes and the case count; what you did not verify.
