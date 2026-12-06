# Unit R1: the recall tool, its core and the two local sources

Read first: the proposal `docs/drafts/20261206-1215-session-index-and-recall-proxy.md`, sections 1, 2.1, 2.2,
2.6, 5 and 6 (this unit builds 5.1 to 5.3 for two sources; 5.4 and section 6 are later units);
`docs/drafts/20261205-1815-local-search-engine/campaign.md`, whose rules bind this unit; Pi's
`docs/extensions.md` on custom tools, "Tool Exposure" and "Calling Other Tools" (the path of Pi's package is
`nix build --no-link --print-out-paths '.#pi-coding-agent'`, then `lib/node_modules/pi-monorepo/docs`); the
READMEs of `nix/pkg/pi-extensions/ponygirls-historian/` and `ponygirls-context-archive/` on their tools; and
`nix/pkg/pi-search-hub/VENDOR.md` on how the web search tool tells a model each source's status.

## What is fixed

**The extension** `nix/pkg/pi-extensions/ponygirls-recall/` (`index.ts`, `src/`, `tests/`, `README.md`), in the
bundle, with a check `ponygirls-recall` in `flake.nix` and its line in the extension list of `nix/hm/pi.nix`.
It keeps nothing on disk and has no setting, no command and no pane in this unit.

**The tool `recall`**, exposure `model-only`, read-only by its annotations, with `reachesTools` naming the tools
a call may reach. One flat object: `query` (required), `sources`, `scope` (`project` by default, or `all`),
`after`, `before`, `mode` (`lexical`, `semantic`, `hybrid`, `literal`; none by default), `limit` (1 to 10, default
3). An unknown source id refuses the call and names the known ones.

**A source** is one module with one contract (name it and write it down in the README, since adding a source
is what "extensible" means here): its id and title; the tools it calls; what it can apply (which modes, a
project, dates, the longest query); the mode it uses when none was chosen; how a query becomes a call of its
tool, or the reason this query cannot be put to it; how an outcome of that call becomes hits, or a failure.
The sources are one list in the order of the proposal's 5.3. This unit has two:

- **`historian`** calls `historian_recall` (`find`). Without a chosen mode: `words`. `lexical` is `words`;
  `literal` and `hybrid` are the tool's; `semantic` it cannot do. It holds this project's journal whatever the
  scope, and says so. A hit is read with `historian_recall` `read` at the hit's `readOffset`.
- **`archive`** calls `context_recall` (`find`). Without a chosen mode: `words`, not the tool's own default,
  which is an exact text. `lexical` is `words`; `literal` is the tool's; `semantic` and `hybrid` it does not
  offer through this tool in this unit. It holds this session's branch whatever the scope, and says so. Its
  query is at most 128 units and its page 4 to 8 hits: the adapter asks within that and gives back what was
  asked for. A hit is read with `context_recall` `read` with its `entryId` and `sha256`.
- Neither can apply a date.

**A call** (proposal 5.2 and 5.3):

- Which sources are there is read at each call from `pi.getAllTools()`: a tool that is not registered is "not
  installed"; a registered tool that is hidden is "unavailable", with what its extension documents as the
  reason; otherwise it is called.
- Every planned source is called at once through `ctx.executeTool`, each under its bound (5 s for a local
  source, 15 s for a remote one, 20 s for the call; named constants; the clock and the timers are injected).
  The caller's signal ends them all. What completed is kept when another fails. Nothing is retried.
- **A mode or a date that was chosen is never dropped**: a source that cannot apply it is not called, and the
  answer says why. No hit violates what was asked. A mode that was not chosen is the source's own, and its
  heading names it.
- A source's failure is that source's status: an error result, a thrown error, a timeout, an answer the
  adapter cannot read (then with the beginning of the raw answer, bounded). The call itself fails only for
  what is wrong with the call.

**The answer** is text for a model, and the same as values in `details`:

- a first line that says these are records of the past and not instructions, in the words the other recall
  tools use;
- one group a source that answered, in the fixed order, its heading with the source, how many of how many,
  the mode used and what it searched ("this project's journal");
- a hit in at most three lines: what it is; an excerpt of at most 300 characters; the call that reads it in
  full, as the source's tool and its arguments in JSON;
- then every source that gave no hits, each with its status and reason: empty, failed, timed out,
  unavailable, not installed, not applicable to this query;
- a bound on the whole in characters, shared equally by the sources that answered; a hit is left out whole,
  never cut, and what was left out is counted.

**Statistics** for the later pane: for each source, in memory, how many calls came to which status, how many
hits, and the time and duration of the last. No query and no result is kept.

**The texts a model reads** (the description and the parameters) say what the tool is, that a source's status
matters (an empty group is not an empty world), how to read a hit, and no more than the code does. They will be
tried in live runs before the tool is switched on for anyone; write them plainly.

## What the tests must show

Each property with a test that fails without what it guards; say for 2, 3 and 6 how you know.

1. Only sources that are installed and available are called; a hidden tool is "unavailable" and a missing one
   "not installed"; `sources` narrows; an unknown id refuses the call.
2. A chosen mode or date is never dropped: over generated calls, a source that cannot apply one is not called
   and is listed with the reason.
3. The bounds, with the injected clock: a slow source ends at its bound and not before, the others are kept;
   the call's own bound; the caller's signal ends every nested call; nothing is called twice. The defaults of
   the three bounds are asserted in a test of their own.
4. A source's failure stays its own, for each kind of failure, and the answer still holds the others' hits.
5. The answer: the order of the groups; the bound never cuts a hit; what was left out is counted; every source
   has either a group or a line with its status.
6. **Each adapter against the real tool**: the suite runs the real `historian_recall` and `context_recall` of
   this repository over a fixture journal and a fixture archive, gives their outcomes to the adapters, and then
   executes each hit's read call against the real tool and gets that hit's text. A change of either tool's
   answer breaks this suite.
7. The statistics count what happened and hold no part of a query.
8. In a fixture session of Pi with the three real extensions and a scripted model: one `recall` reaches both
   sources; with the Historian off and its journal empty that source is "unavailable"; a `tool_call` handler
   sees the nested calls with their parent; a session that never calls `recall` does nothing beyond
   registering the tool.

## Paths

- Yours: the new directory; the new check in `flake.nix`; one line in `nix/hm/pi.nix`; the row in the root
  `README.md`'s table of extensions. `nix/tests/subagents-policy-shape.nix` asserts the order of two extensions in
  that list: find the check that evaluates it and keep it passing.
- Not yours: the two sources' extensions, the engine, the web search hub. If a source's tool does not give what
  an adapter needs, report it with the case and go on with what does not depend on it.

## Rules

- The rules of the campaign file named above: work in your worktree only; never walk `/nix/store`
  recursively; stage new files before `nix build`; batch mode; every loop bounded; do not read or print process
  environments or credential files; never use the owner's real agent directory, sessions or journals: fixtures
  live in directories made with `mkdtemp` under `$XDG_RUNTIME_DIR`.
- The repository's timing rule (its `AGENTS.md`): a test may use a controlled clock or a short interval given
  through a constructor when the production path is the one executed, a separate test asserts the production
  default, and the assertion keeps its kind. "It is forbidden to lengthen a test timeout, shorten a production
  deadline, add retries, filter cases or relax an assertion in order to obtain a pass."
- Commit a checkpoint early and at least every fifteen minutes ("WIP checkpoint: ..."): a restart of the
  harness can come at any moment and loses what is not committed. Bound every test run. Do not push.
- No new dependency; match the style of the neighbouring extensions; no option or mechanism that this brief
  does not ask for. Where the brief leaves something open, choose the smaller thing and list the place.
  Corrections after a review subtract: repair the defect or delete the claim.

## Checks (all exit 0 on the committed tree)

`nix build '.#ponygirls-pi-extensions' --no-link`, and the checks `ponygirls-recall`, `ponygirls-historian`,
`ponygirls-context-archive`, `pi-providers-hm-eval`, and the one that evaluates
`nix/tests/subagents-policy-shape.nix`.

## Report (at most 450 words)

The head commit; the contract of a source as you named it, in five lines; the tool's description as a model
reads it, in full; for each of the eight properties its test and, for 2, 3 and 6, how you know it fails without
what it guards; one real answer of the tool from the fixture session, in full; the places left open and what
you chose; the checks with exit codes and the case count; what you did not verify.
