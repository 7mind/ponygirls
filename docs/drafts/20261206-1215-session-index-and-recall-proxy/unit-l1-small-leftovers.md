# Unit L1: three flaws of the row "Hybrid search", and the SDK's version in the subagents' words

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

Two leftovers of the search work, recorded when their units landed and asked for now by the owner ("you
should do everything including \"Can be left for a later session\" items").

## Part 1: the row "Hybrid search" of `/context-archive settings`

`nix/pkg/pi-extensions/ponygirls-context-archive/src/hybrid-panes.ts` and what draws it. The design the owner
confirmed is the mockup of the search settings panels (inbox Q486: "Confirmed as proposed, with all six
defaults."; `docs/drafts/20261206-0400-search-settings-panels.md` and the directory of its name). Three
things differ from it or from the truth:

1. **A refused save shows its message twice** (a file that is a link, a file that cannot be read). It is
   shown once, where the confirmed design shows it.
2. **The description calls any link "a link into the Nix store"** (`MANAGED`). The code refuses every
   symbolic link, whatever it points at. The sentence says what is true: the file is a link, set by the
   host's configuration or by hand, and is not written here.
3. **The fact of the embedding service reads `search-defaults.json names <host>`**, which is not the
   mockup's wording. It reads as the confirmed mockup has it; where the mockup's words would be untrue of the
   code, keep the true words and say so in the report.

Each with a test on the rendered rows at 100 and 60 columns that fails before the change. Nothing else of the
panes changes: every other rendered row of the landed tests is the same.

## Part 2: the SDK's version in the subagents extension

`nix/pkg/pi-extensions/ponygirls-subagents/`. Its check was repaired today against Pi SDK 1.8.0
(`tests/verified-sdk.ts`, `VERIFIED_SDK_VERSION`); its words still say 1.1.0: ten error messages in
`src/worker.ts` ("pinned SDK 1.1.0 required"), the README (lines 3, 38 and 576), and comments in
`src/policy.ts`, `src/governing-runtime.ts` and `src/deterministic.ts`.

1. First find out what `GOVERNING_RUNTIME_PI_VERSION` (`src/governing-runtime.ts`) does: where it is read,
   and whether anything compares it with the SDK that is running. Report it.
2. Words only: the error messages, the README's sentences and the comments name the version the extension
   is verified against, from one place where the source can name one (a constant the messages are built
   from), so that the next change of version is one line. **No behaviour changes**: no check is added,
   removed or made to compare another value. If the constant of 1 gates behaviour and is wrong, do not
   change it: report it, and it becomes a decision.
3. A comment that says what was verified against the old SDK and was not verified again (the exact text of a
   prompt of the SDK, the openers of user frames) keeps its claim true: either you verify it against 1.8.0
   and say how, or the comment says which version it was verified against.

The extension is the harness that runs every subagent of every session, yours included: change nothing that
runs differently.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-context-archive/` (part 1) and
  `nix/pkg/pi-extensions/ponygirls-subagents/` (part 2), and the shared pane parts in `ponygirls-pi-ui` or
  `ponygirls-pi-settings` only if flaw 1 is theirs; then say what you changed there and which other panes it
  touches.
- The base of the unit is the main line commit that your task message names.
- A checkpoint commit at least every fifteen minutes; every run bounded; no push. No session of Pi in the
  owner's `~/.pi/agent`.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-context-archive`, `ponygirls-subagents`, `ponygirls-pi-ui`, `ponygirls-pi-settings`,
  `ponygirls-historian`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 250 words)

The head commit; for each of the three flaws the line changed, the words before and after, and its test; what
`GOVERNING_RUNTIME_PI_VERSION` does; the places of part 2 changed and the one place the version now stands;
what you verified against SDK 1.8.0 and what only carries the old version's name; the checks with exit codes
and case counts; what you did not verify.
