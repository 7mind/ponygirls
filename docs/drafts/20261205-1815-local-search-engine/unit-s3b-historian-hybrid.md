# Unit S3b: `historian_recall` finds by words and meaning

Read first: `campaign.md` in this directory (rules with their sources; section 4: who is trusted, the rule on
merging, known limits); `unit-s3-historian-recall.md` (the contract of the tool as landed, which stays in force
for everything this unit does not name); the README of `nix/pkg/pi-extensions/ponygirls-pi-search/` on the
embedding client, on semantic and hybrid search (`openSemanticSearch`: `step`, `hybrid`, `status`, `close`;
`TextSource`; `pending`; adoption and hold; the refusals), on the settings (`readSearchSettings`) and on
`SearchIndex.read`; `semantic-check-results.md` (what a ranking by meaning did on real text: prose did best, and
it misses); and the README of `nix/pkg/pi-extensions/ponygirls-historian/` from "`historian_recall`" on.

**Base:** the commit your task message names. Work only in your worktree; commit there (one commit per finished
part); do not push.

## Purpose

The owner asked for a hybrid search behind the Historian's tool. `find` has two modes, `words` and `literal`, in
the journal's order. This unit adds a third, `hybrid`: the titles and claims of the latest revisions ranked by
the join of a word ranking and a ranking by meaning, for a model that remembers what an episode was about and not
its words. The engine does the ranking; this unit embeds the journal's texts in bounded pieces of work, maps the
engine's hits to claims, and keeps every failure of that half away from the Historian and from the two other
modes.

What can go wrong, in the order of what it costs: the Historian's capture, commit or upload disturbed; a session
stalled by a search; a model taking a partial ranking for a whole one; text sent to a service that the host's
configuration did not name.

## What is fixed

- **When the mode exists.** When the engine's settings (`readSearchSettings` on the agent directory) name an
  embedding service. They are read once when the tool is registered for a session; a faulty file is "no service"
  for the mode, with its reason in the status, and breaks nothing. Without a service the tool's description and
  parameter texts are the landed ones, and `mode: "hybrid"` is refused with a reason that says no embedding
  service is configured. With one, the description gains at most two sentences and the mode's parameter text one
  word; they say that the mode ranks by meaning as well as by words, that it may miss, and what `pending` is.
- **What is sent, and where.** The titles and claims of the latest revisions of this project's journal, to the
  service the settings name, and the model's queries. Nothing else: no evidence text, no earlier revision. The
  README says so, and so does the description of the option `programs.pi.search.embedding` in `nix/hm/pi.nix`
  (one sentence there, naming the Historian; yours for that sentence only).
- **Embedding is done inside a `find` of this mode, and nowhere else.** A call first brings the text index up to
  date as today (its bound unchanged), then gives the engine steps until nothing is left or a named budget ends
  (by the injected clock; of the order of two seconds; each step one request of at most the engine's batch), then
  asks the engine for the page. No handler of the extension, no timer and no other action or mode starts a step
  or opens the semantic half. A session that never asks in this mode pays nothing.
- **The answer.** The engine's `hybrid` over the indexed texts of latest revisions, best first; each hit as in the
  other modes (episode, title, status, revision, section, basis, `readOffset`), with an excerpt that is the
  beginning of the ranked passage, bounded as the other excerpts are. Beside the hits: `pending`, the engine's
  count of passages that could not take part by meaning; `unindexed`, as today; `nextOffset`. While either is
  above 0 the ranking is partial and may change between calls; the description says so in a few words. A hit
  whose claim is no longer of a latest revision (the journal moved on) is dropped and counted in `pending`.
- **The texts the engine embeds** come from the journal through the engine's `TextSource`, by key and digest; a
  text the journal no longer has is "unavailable" to the engine and is removed from the index by the next
  bringing up to date.
- **Failures.** The service down, slow or failing; the settings faulty; the addon unable to load; the engine's
  open or a step or a query throwing; a hold (the service answers under another identity): `hybrid` is refused
  with the reason, `words`, `literal`, `list` and `read` answer as before, the reason is shown once in the status
  line of the index, and nothing is retried in a loop: the engine's back-off decides when a request is made
  again, and after a hold the mode is refused until the next session. A request in flight is aborted when the
  controller is disposed, and nothing it returns afterwards is used. No rejection is left unhandled.
- **The Historian is not touched**: nothing is written to the journal; no lock or transaction of the journal is
  held while a request to the service is out; capture, the worker, the upload and the panes are as before.
- **Reads of the index** by all three modes move from `SearchIndex.transaction` to `SearchIndex.read` (unit E1),
  so that two sessions of one project that search at the same moment do not wait for each other. A write (the
  bringing up to date) stays a write transaction of its own, before the read.
- **One flat parameter object**, as today. No new setting, command or pane.

## What the tests must show

The engine, the store and the graph are real; the embedding service is scripted (the engine's own tests show how:
a scripted `EmbeddingService` is passed in, no socket is opened). Each property with a test that fails without
it; say for 1, 3 and 6 how you know.

1. **Without a service** the tool's description and schema are the landed strings, `hybrid` is refused with the
   reason, and the semantic half is never opened.
2. **End to end with a service**: a journal is searched in mode `hybrid` until `pending` is 0; a query in other
   words than a claim's finds that claim among the first hits (scripted vectors make it so); every hit reads back
   at its `readOffset`.
3. **`pending` and `unindexed` are true**: before anything is embedded, when the budget ends in the middle, after
   a new revision is committed by another connection, and when the journal moved on under a ranked hit.
4. **Bounded work**: a call ends at its budget by the injected clock with the texts that are left counted; at
   most one request a step; no step and no opening of the semantic half in any handler, in `list`, `read`, or the
   two other modes (count the calls of the scripted service and of the engine's open).
5. **Only latest titles and claims are sent**: over generated journals with evidence and earlier revisions, the
   scripted service never receives a text that is not a title or a claim of a latest revision (or a query).
6. **Failure isolation**: for each failure named above, at each call into the semantic half: the other modes and
   actions answer as before, `hybrid` is refused with the reason, the status shows it once, the journal is
   unchanged, and after a hold no further request is made. A rejection that arrives after the controller is
   disposed is neither used nor unhandled.
7. **Two readers**: two searches on one index from two connections do not wait for each other (a reader open on
   one connection while the other reads and a third writes).
8. The landed tests of `list`, `read`, `words` and `literal` pass unchanged, except where the move to `read`
   requires an edit; list each such line with its reason.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-historian/` (sources, tests, README: the tool's section gains the mode,
  what is sent, what happens when the service fails, and what `pending` means); the check `ponygirls-historian`
  in `flake.nix` where it needs something for the semantic half; one sentence in the description of
  `programs.pi.search.embedding` in `nix/hm/pi.nix`.
- Not yours: the engine (report a gap with what you did instead); every other extension; the journal's schema;
  the Historian's settings.

## Rules

- Tests use generated journals and a scripted service only: no journal of the user's, no request to a real
  service, no credential file.
- This unit is not merged when it passes its gate (campaign.md, section 4): a replay on the host's journals with
  the local embedding service comes first, as a task of its own.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-extensions' --no-link
nix build '.#checks.x86_64-linux.ponygirls-historian' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-context-archive' --no-link
nix build '.#checks.x86_64-linux.pi-providers-hm-eval' --no-link
nix build '.#checks.x86_64-linux.pi-search-hm-eval' --no-link
```

## Report (at most 500 words)

What was built; the commits; the count of tests; the result of each acceptance command and the names of other
checks you ran; the two texts a model reads with a service configured (the description's addition and the
parameter text); the named numbers with a reason each; each existing test line you changed, with its reason;
where the brief left behaviour open, with the option you took; gaps of the engine, if any; what you did not
verify.
