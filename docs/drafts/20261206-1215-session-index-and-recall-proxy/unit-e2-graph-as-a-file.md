# Unit E2: the engine's vector graph as a file, and a search by meaning narrowed to groups

Brief of 6 December 2026 for one agent. Read `review-rules.md` in this directory first; it binds the unit.

## Why

The session index (`nix/pkg/pi-extensions/ponygirls-session-index/`) gets its second stage: search by meaning
over the conversation of every session of a host (the proposal
`../20261206-1215-session-index-and-recall-proxy.md`, sections 3.3, 4.5 and 4.6, accepted by the owner; the
owner asked on 6 December that it be built in this session, against the model that is served now). That is
about 339,000 chunks. The engine (`nix/pkg/pi-extensions/ponygirls-pi-search/`, `@ponygirls/pi-search`) cannot
serve it as it stands, for two reasons its README states:

- **The graph lives in memory and is built from the table at every start** ("The graph"): 0.6 to 1 ms an
  insertion, so 3 to 11 minutes at this size, in every process. The session index answers each question in
  a process of its own, which must answer within 4 s.
- **A search by meaning refuses a scope of groups** (`scope-of-groups`). The session index narrows every
  question to groups: a group is a session file, and a project is a set of them.

The proposal's answer, which this unit builds in the engine and nowhere else: the graph becomes a file that
one process writes and every other process maps; a reader ranks the few vectors newer than the file exactly
and reports what has no vector. The facts about the addon that this rests on are measured in
`docs/drafts/20261205-1815-local-search-engine/usearch-addon-facts.md` (a viewed index opens in
milliseconds whatever its size, is immutable, and keeps answering after another file took its path).

## What is fixed

1. **One writer, by the caller's word.** A graph that is opened for writing is the in-memory graph of today,
   and can be saved to a directory the caller names and resumed from what was saved there (so that a writer
   that starts again does not build from the first vector). The engine does not arbitrate between writers:
   the caller guarantees there is one (the session index's worker holds a lease). Two writers are a caller's
   fault; say what happens, and make it a detected fault where that is cheap.
2. **Readers map.** A graph opened for reading maps the newest saved file and never builds. It answers
   `nearest` from the file for the vectors the file holds, ranks exactly the live vectors that are newer than
   the file, up to a named bound, and counts as `lacking` what it ranked in neither way. It notices a newer
   file at a call and maps it; a file it has mapped goes on answering while it is replaced.
3. **A reader never ranks from a file that is not what the store says it is**: another space (a model
   adopted since), another generation than the store names, a file cut short by a crash, a file of another
   format of the engine. Whatever the writer was doing when it died, a reader finds either the generation
   before or the new one, whole, and says which vectors it lacks. How the store and the file are tied (a
   generation named in the store and in the file's name, a rename, a row) is yours to design; state it and
   test every point where the writer can die.
4. **Every answer is checked against the table as today**: a hit is a chunk of the index now, in scope, with
   the score of its own stored vector, in the order of `exact`. Keys of vectors that are no longer live are
   dropped from answers; the writer rebuilds as today when their share passes its bound, and the next save
   carries that.
5. **A scope of groups** is accepted by `nearest` and `nearestHeld`, and by `semantic` and `hybrid` of the
   semantic layer, with the meaning the word search gives it (unit X1): a scope of few live vectors is
   ranked exactly; a larger one is asked of the graph and filtered, as a scope of keys is. The refusal
   `scope-of-groups` goes.
6. **The semantic layer can be given its graph**: an object for a writer (it steps: embeds, stores, lets the
   graph take in vectors, saves when due and when asked) and one for a reader (it answers `semantic` and
   `hybrid` and never steps, embeds a document or writes). `status()` says for each what the file holds and
   what is lacking. What the layer does today with a graph of its own stays, for the Historian and the
   context archive, byte for byte in their answers.
7. **What it costs, measured** on synthetic vectors in clusters, 339,000 of 768 dimensions and the same of
   128 (the model that is coming), on this host, with the load said: the file's size; a save and a resume;
   a reader's opening and its resident memory, and that of two readers of one file; the writer's resident
   memory; `nearest` under scope `all`, under a scope of groups of 1,000 and of 100,000 vectors, and with
   1,000 and 4,000 vectors newer than the file; agreement with `exact`. Put the figures into the README where
   it now says what a graph costs, and correct what became untrue there.

## Tests

- The points of 3: for each step of a save at which the writer can die (a controlled fault, not a kill at a
  guessed time), a reader opened afterwards answers from a whole generation and its `lacking` is right; a
  file of another space, of another generation and one cut short are each refused by what they are.
- A reader that mapped generation N answers the same while N+1 is written, and from N+1 at its next call
  after the store names it.
- For random corpora and scopes (all, keys, groups; small and large), the reader's `nearest` equals the
  writer's in-memory `nearest` over the same state, and both agree with `exact` as the README's bound says.
- The tail: vectors put after the last save are ranked exactly up to the bound and counted beyond it.
- 5: the rows of unit X1's tests of a scope of groups, for the search by meaning.
- The landed tests of the Historian's and the archive's use of the semantic layer pass unchanged.
- Each test fails without what it guards; for three of them say how you know.

## Paths and rules

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/`, its check's wiring in `flake.nix`, and a trial script
  under `scripts/experiments/local-search/` for 7. Not yours: any consumer of the engine. If the addon
  (`usearch-node`) lacks a call you need, say so before you work around it.
- The base of the unit is the main line commit that your task message names.
- The version rule of the engine holds: an index written by the landed engine opens and loses nothing; say
  what the first opening does. A consumer that never asks for a file sees no file.
- A checkpoint commit before any long run and at least every fifteen minutes; every run bounded; no push.
  No session of Pi in the owner's `~/.pi/agent`. The trial's files live in a private directory under
  `$XDG_RUNTIME_DIR`, removed afterwards; the host is shared, so run it at a lowered priority.
- Checks on the committed tree, all exit 0: the bundle `.#ponygirls-pi-extensions`, and the checks
  `ponygirls-pi-search`, `usearch-node`, `ponygirls-historian`, `ponygirls-context-archive`,
  `ponygirls-session-index`, `pi-providers-hm-eval`, `subagents-policy-shape`.

## Report (at most 450 words)

The head commit; how the store and the file are tied, in five lines; the interface a writer and a reader
have (signatures); what happens with two writers; the figures of 7 in a table; what the first opening of a
landed index does; the checks with exit codes and the case count; what you did not verify. The session
index's unit (X5) is briefed from your report: say plainly what its worker must call and when, and what its
question process must call.
