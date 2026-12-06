# Unit R6: Blabber as a source of `recall`, under Blabber's own guard

The owner asked for Blabber among the sources of `recall`. Unit R2 built its adapter and withdrew it in review,
for the reason below. The owner then decided (inbox Q491, 6 December 2026, in full): "Bring it in by changing the
Blabber extension's guard to cover forwarded results (a new unit)." This is that unit.

Read first: the README and `src/` of `nix/pkg/pi-extensions/ponygirls-recall/` (units R1 and R2: the contract of
a source, the call, the layout of an answer); the Blabber extension `nix/pkg/pi-extensions/ponygirls-blabber/`
(its README; in `index.ts` the handler of `context`, the marks it parses, the tool's schema and how its modes
are advertised); `review-rules.md` in this directory; `docs/drafts/20261205-1815-local-search-engine/campaign.md`,
whose rules bind this unit. The withdrawn adapter, its recording against Blabber's real server and its tests are
in the history of unit R2 (commits `77643ead9`, `c35e4c5bb`, `f5818537b`; withdrawn in `7afa2216e`): recover
what is right in them, do not write them again.

## Why it was withdrawn (the two findings of R2's review, in the reviewer's words)

> **blabber-membership.** In an enabled fixture session, search for a distinctive message via both `blabber` and
> `recall`, then `/blabber disable` and take another turn without compacting. The provider receives the direct
> result as withheld, but still receives the original message excerpt in `recall`'s top-level tool result.
> `src/tool.ts` copies text and discards Blabber's membership details, and the existing guard in
> `ponygirls-blabber/index.ts` only recognizes `toolName === 'blabber'`. This also lets a hit's unqualified
> `read` point into a different room after a room change.

> **blabber-mode-applicability.** Enable Blabber without running a search, then ask `recall` for
> `sources:['blabber'],mode:'hybrid'`. The adapter attempts the call and Pi refuses the argument, so Recall
> reports `failed`, not `not applicable` with no call. The same happens even after warm-up on a lexical-only
> server. [The tool] advertises lexical before the first search, then only the discovered modes.

## What is fixed

1. **The invariant.** Of a room's text, a provider receives through `recall` exactly what it would receive of
   Blabber's own search result made under the same membership (endpoint, account, room): withheld while Blabber
   is disabled for the session or the membership is another one, shown again when it is the same again. Never
   longer, never in another form.
2. **One policy, in one place.** The guard is Blabber's: the conditions, the parsing of the mark and the text
   that stands in for what is withheld are the ones its handler already has, applied by the same code. `recall`
   gains no handler and no knowledge of memberships.
3. **How Blabber finds what was forwarded: by data, not by reading prose.** A result of `recall` that holds text
   of another tool's result says so in its `details`, for each such part: the tool it came from, that result's
   own `details` unchanged (for Blabber: the mark its guard parses), and which block of the content holds it.
   The text of a guarded source is a content block of its own. Blabber's handler replaces that block and only
   that block; the other sources' groups of the same answer stay. A forwarded part of Blabber whose mark does
   not parse is withheld.
4. **An answer without a guarded source is what it was**: one block, the same bytes as on the base, for every
   case of the landed suites.
5. **The contract is written down and is general**: recall's README says, as part of the contract of a source,
   how an adapter marks its results as forwarded under their tool's guard, and Blabber's README says what its
   guard covers. Only Blabber uses it now. No registry, no event bus, no dependency of one extension's code on
   the other's: the two agree on the shape of `details`, stated in both READMEs and held by a test in each.
6. **A hit's `read:` line cannot lead into another room.** It names the room it was found in if the tool's own
   read takes one; if it takes none, say so and give the hit no read line that could mislead. The line is part
   of the block and goes when the block is withheld.
7. **Modes**: the adapter offers what the registered tool accepts now (read from the tool as registered in the
   session, not from a constant), and a mode it does not accept makes the source not applicable, without a
   call and without another mode in its place. If the contract of a source has to give an adapter the registered
   tool for this, extend it by that and nothing else, and say so.
8. **Availability**: the tool is hidden until a room is attached; `recall` reports that as it reports any
   hidden tool, with Blabber's own reason.
9. **The texts a model reads** gain `blabber` where the other sources are listed, and stay true.

## Other ways a room's text travels: report, do not build

List every other way by which the text of a Blabber search result can reach a provider later in a session:
a compaction summary, the context archive and `context_recall`, the Historian's capture, the record of nested
calls that Pi keeps on `recall`'s result message, a resumed or forked session. Say for each whether Blabber's
own result is guarded there today (with the place in the code), and show that the forwarded copy is treated the
same. Where Blabber's own result is not guarded, build nothing: the report names the gap and the owner decides.

## What the tests must show

1. In a fixture session with both extensions and Blabber's server as its own tests run it: search a distinctive
   message through `blabber` and through `recall` (with another source answering in the same call); then, for
   each of: Blabber disabled; another room; the first membership again: what the next request to the provider
   holds. The direct result and the forwarded block agree in every state; the other source's group is there in
   every state. Without the guard's new branch this test fails: show it.
2. The marking: the block boundaries and `details` of an answer with a guarded source; the answers of the landed
   suites byte for byte as before.
3. The guard: a forwarded part with a mark that does not parse, with a block index outside the content, or of a
   tool that is not Blabber's: what happens to each, and that Blabber's own results are treated as on the base
   (its landed tests unchanged).
4. Modes: cold, warm on a server with lexical only, warm on a server with the mode asked for.
5. The read line after a change of room.
6. The adapter against answers recorded from Blabber's real tool, as R2's sources have them.

## Paths, rules, checks

- Yours: `nix/pkg/pi-extensions/ponygirls-blabber/` (the handler, its tests, the README) and
  `nix/pkg/pi-extensions/ponygirls-recall/` (the adapter, the marking, tests, README, the lists in the texts).
- Not yours: the Blabber service and its clients outside the extension, any other extension. If the invariant
  cannot be had within these paths, stop and report.
- Fixtures hold nothing of a real room. Never the owner's `~/.pi/agent`. Never walk `/nix/store` recursively;
  stage new files before `nix build`; every run bounded; a checkpoint commit at least every fifteen minutes; no
  push.
- Checks, all exit 0 on the committed tree: the bundle, `ponygirls-recall`, `ponygirls-blabber`,
  `ponygirls-historian`, `ponygirls-context-archive`, `pi-providers-hm-eval`, `subagents-policy-shape`. The
  repository's rule: "A task that changes Chronicle, Haystack, Manure, Blabber or `shared/` is complete when the
  verify target of every service it touches builds on the final tree" (`scripts/verify blabber`). Find out what
  that target covers; if it covers anything this unit changed, run it and report it as the rule says (the
  command, the source's identity, which checks were built and which reused, the counts). If it does not, say so
  with the place that shows it.

## Report (at most 450 words)

The head commit; the shape of the marking in `details`, quoted; what changed in Blabber's handler, in lines; for
each of the nine fixed points its test and, for 1 and 3, how you know it fails without what it guards; the table
of the other ways a room's text travels, with the gaps named; the checks with exit codes and counts, and what
`scripts/verify blabber` covers; the tool's description and parameter texts as they now read; what you did not
verify.
