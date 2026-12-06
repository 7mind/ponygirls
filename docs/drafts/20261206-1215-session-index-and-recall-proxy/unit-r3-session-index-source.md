# Unit R3: the session index as a source of recall

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

The owner asked for one recall tool over every search and recall source, the local index of Pi sessions among
them (the proposal `../20261206-1215-session-index-and-recall-proxy.md`, sections 4 and 5). The tool `recall`
is live with six sources. The session index has its tool since unit X3: `session_recall` of
`nix/pkg/pi-extensions/ponygirls-session-index/` (read its README: the switch, the tool's three actions, what
an answer claims, the bound of a question). This unit adds it to `recall` as the seventh source.

## What is fixed

1. **One module under the contract of a source** (`nix/pkg/pi-extensions/ponygirls-recall/README.md`), as the
   other six. It calls `session_recall` with the action `find` and reads the outcome's `details` (the tool
   gives its answer there as data: `src/tool.ts` of the session index), never the text. It imports nothing of
   the session index; an answer of another form than it expects is `unreadable`.
2. **Place in the lists**: the label `Session index`, as the pane's design note names the source
   (`docs/drafts/20261206-1300-recall-and-session-index-panes.md`, section 3, which the owner confirmed); its
   place in the fixed order of groups is that note's: after the Historian and before Chronicle. The id is
   yours to choose in the manner of the other six; say what you took.
3. **The mapping.** No mode chosen, or `lexical`: the tool's mode `words`; the heading says which, as the
   other local sources say it. `literal`: `literal`. `semantic` and `hybrid`: not applicable, no call, with the
   reason that this source matches words and exact text only. `scope`, `after`, `before`: passed as they are
   (the tool has all three); `limit` as the others. A query the tool would refuse (read its bounds) makes the
   source not applicable with that reason and no call, as unit R1 does for the Historian.
4. **Availability is the tool's own**: while the session index is switched off its tool is registered hidden,
   and the source is `unavailable` with a reason that says the session index is switched off for this session;
   not registered: `not installed`. Decided by the one `presence()` of `src/call.ts`.
5. **What the tool says about its own answer is kept**: an answer that says the index has not read everything,
   or that an exact text was counted "at least", or that a page was refused, becomes the group's bounded
   one-line note (the layout's `partial`), in the tool's own figures; an answer "timed out" is this source's
   `timed out`; an error result is its failure. No hit is shown from an answer that is not whole in a way the
   tool marks as unusable.
6. **A hit** names the session (its id, its name where it has one, its start, its project, and "this session"
   where the tool marks it), carries the tool's excerpt cut to the layout's bound, and its read line is
   `session_recall` with the action `read`, the session and the place of that hit, valid for the real tool.
7. **The bound**: this is a local source (5 s). The tool bounds a question at 4 s and starts a process for it;
   say from the tool's README and a measurement in your fixture session how long a refused, a timed-out and an
   ordinary call take against the 5 s, and assert the production constants of both sides where the margin is
   computed. If the margin is not there, report it; do not change either bound.
8. **The texts a model reads** gain the source in the lists of the description and of the parameter texts, in
   the words the other sources have, and nothing else changes in them.
9. **The pane `/recall`** shows the source as one more row with no change of the pane; a test asserts it.

## Tests

- Fixtures recorded from the real tool on controlled session files, as unit R2 did for the services and R6 for
  Blabber: a script under `tests/real/` that writes session files, runs the session index's own worker (its
  test support shows how), calls the registered tool as Pi would, and records raw outcomes: hits in
  conversation and in activity, no hit, both scopes, dates, a literal counted "at least", an index that is
  behind, the tool hidden. The check runs the adapter against the recorded outcomes.
- A real session with both extensions and the switch on: one `recall` whose group of this source has hits;
  each hit's read line executed against the real tool gives that passage. With the switch off: `unavailable`,
  no call.
- The mapping table of 3, every row; 5 for each state; unknown forms of an answer are `unreadable` and never
  a guessed hit.
- Every landed test of `recall` passes; where a test names the list of sources it follows, and nothing else.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-recall/` and its check's wiring in `flake.nix` if the fixture needs
  the session index laid out beside it. Not yours: the session index, any other extension.
- The base of the unit is the main line commit that your task message names. Another unit (X3b) changes the
  session index now: a tool result that is under a tool's guard is no longer indexed, and the line of a count
  gains a clause where the asking session is among the matches. Neither changes the form of `details` as far
  as the coordinator knows; read data, not prose, and that unit cannot break you.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push. No session of Pi in the
  owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle, `ponygirls-recall`, `ponygirls-session-index`,
  `ponygirls-blabber`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 350 words)

The head commit; the id, label and place taken; the mapping as built; the margins of 7 with their figures;
what each state of 5 becomes; the description and parameter texts as they now read, in full; one real answer
of `recall` with this source's group, and one with the switch off; the checks with exit codes and the case
count; what you did not verify.
