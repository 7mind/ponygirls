# Unit S5b1: a hybrid mode of `context_recall` `find`, behind a switch that is off

Read first: `campaign.md` in this directory (rules with their sources; section 4: who is trusted, and the known
limits); the README of `nix/pkg/pi-extensions/ponygirls-context-archive/` (above all "Search by words" and "The
search index", which you wrote) and of `nix/pkg/pi-extensions/ponygirls-pi-search/` (the sections on the embedding
client, on semantic and hybrid search, and on the settings); `semantic-check-results.md` in this directory, which
is why this unit is an experiment's part and not a feature.

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

## Why, and what this unit is not

The owner decided (inbox Q459): archived tool output is embedded only after an experiment shows that hybrid search
answers questions that literal and word search miss, without losing any that literal search answers. A first check
of the ranking alone was undecided (46 of 100). The owner then decided (Q476) to build the second stage: "a hybrid
mode of the archive behind a switch that is off, and a comparison of models answering questions with each mode".
This unit is the first half: the mode and the switch. The comparison is another unit, which drives what you build.

So: **with the switch off, which is the state of every session of every user, nothing changes.** That sentence is
the unit's first requirement and its reviewers' first question.

## What is fixed

**The switch.** A file in Pi's agent directory, `context-archive-hybrid.json`, with `{"version":1,"enabled":true}`.
Absent: off. Read once at `session_start`; a file that is there and faulty is off, with the reason in the status
view, never a broken session. No command, no pane, no Home Manager option, no change to the format of any file the
extension reads today.

**Off.** The tool's name, description, parameter schema and answers are what they are today, to the byte; no
object of the engine's semantic half is created; no request is made; the handlers gain no work beyond that one
small read at `session_start`. A `find` with `mode: "hybrid"` is answered as an unknown mode is today.

**On, and an embedding service is configured** (`readSearchSettings` of the engine, on Pi's agent directory, gives
an embedding configuration; none: the mode is refused with that reason):

- **The tool**, registered with a description and a `mode` text that name the third mode, as short as the present
  ones: `hybrid` takes a question or a description in ordinary words and ranks the archived passages by words and
  by meaning together; it may miss, and a literal confirms an absence.
- **The answer** of `find` with `mode: "hybrid"`: the passages of the archives on the current branch, best first,
  from the engine's `hybrid` under a scope of that branch's documents. Each hit: `entryId`, `sha256`, an excerpt
  of the passage bounded like the other modes' (around the first asked word if the passage holds one, otherwise
  from the passage's start), `readOffset` and `readLimit` with which `read` returns the excerpt. With the hits:
  how many passages could not take part because they are not embedded yet (`pending`), how many archives the text
  index does not hold (`unindexed`), and `nextOffset`. Whatever hands an original's content out hashes it at that
  moment, as in the other modes. The engine's refusals reach the model with their reason.
- **Embedding in the background.** At the boundary that archives a batch, after the text index was filled, one
  step of the engine's semantic object is started if none is in flight. The handler does not wait for it. At most
  one request to the service is in flight; the next step starts at a later boundary; there is no timer and no
  loop. A step in flight is aborted at `session_shutdown` and at `session_start`. Nothing a step throws or rejects
  with escapes: no unhandled rejection, in any order of events.
- **The texts** that the engine embeds come from the branch's originals, verified against their manifests as
  `read` verifies them; an original that does not verify is unavailable to the engine, and is not sent.
- **Failure.** Whatever the semantic half throws (the settings, the service, the addon that cannot load, the
  index) is recorded once in the status view; `hybrid` is refused with the reason; archiving, `list`, `read` and
  `find` in its two other modes go on as before. After the engine holds (the service answers under another
  identity) the mode is refused with that reason until the next session.
- **What a model and a user are told.** With the switch on, the texts of archived tool results are sent to the
  configured embedding service, and the extension makes requests that are not the model's: the README says both
  in the section on the switch, and that its opening sentence ("no ... timer, or extra inference request") holds
  with the switch off.
- **For the comparison unit**: the object that the boundary drives is constructed with its ports (the engine's
  opener, the service, the clock) and has one method that runs a step and returns the engine's report, so that a
  script can embed a prepared session to the end by calling it in a loop, and then call the tool's own `find`.

**Known and accepted for this unit** (campaign.md, known limits): the graph counts its live keys at each step,
which is felt at the largest sessions; one step a boundary embeds a large session slowly. Both are the experiment's
to judge, and neither applies while the switch is off.

## What the tests must show

1. **Off is today.** Without the file: the registered tool's description and parameter schema equal the ones at
   your base, as strings; a `find` with `mode: "hybrid"` gives the answer an unknown mode gives at your base; no
   semantic object is made and a scripted service records no request across a session with boundaries and finds;
   the event-cost tests pass untouched.
2. **On, end to end**, with the engine's real store and graph and a scripted embedding service (as the engine's
   own tests script one): outputs are archived, boundaries run, steps complete; `hybrid` ranks first the archive
   whose passage the scripted vectors put nearest; `pending` is the true count before the steps complete and 0
   after; every hit's `read` at its `readOffset` returns its excerpt; a changed original is refused as in the
   other modes.
3. **A boundary does not wait.** With a service that never answers: the boundary handler returns; a second
   boundary starts no second request; shutdown aborts the request; no unhandled rejection (the test fails on one).
4. **Failure isolation**, for a service that fails, a semantic half that throws when opened, and an addon that
   cannot load: archiving, `list`, `read`, `find` literal and words answer as without the switch; `hybrid` is
   refused with the reason; the status shows it once.
5. **Scope.** A hit is never of an archive that is not on the current branch.
6. **Only verified text is sent**: the scripted service records what it was sent; an original changed after its
   manifest is not among it.
7. **Each refusal** reaches the model with its reason: no service configured; faulty settings; held.

Show once that test 1 can fail (register the extended description without the file), restore, and say so. Timing is
not asserted beyond "returns while the request is in flight". Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-context-archive/` (code, tests, README); in `flake.nix` only what the
  extension's check needs.
- Not yours: the engine (`ponygirls-pi-search`; another unit changes the word leg of its `hybrid` now, without a
  change of interface; if the engine lacks something, report the gap and what you did instead); other extensions;
  the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-extensions' --no-link
nix build '.#checks.x86_64-linux.ponygirls-context-archive' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.pi-providers-hm-eval' --no-link
```

and every other check that depends on the extension or on the bundle (you listed them in unit S4).

## Report (at most 600 words)

What was built; the commits; the count of tests; each acceptance result; the tool's description and `mode` text
with the switch on (the text itself), and the proof that they are unchanged with it off; the answer's members in
mode `hybrid`; how the step in flight is owned and aborted; existing tests whose lines changed, with the reason;
every place where this brief left behaviour open, with the option you took; and what you did not verify.
