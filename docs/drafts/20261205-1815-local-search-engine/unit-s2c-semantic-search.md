# Unit S2c: semantic and hybrid search, with embedding in the background

Read first: `campaign.md` in this directory (rules with their sources, and who is trusted; they bind this unit);
sections 5 and 6 of `docs/drafts/20261205-1815-local-search-engine.md` (the proposal); the README of
`nix/pkg/pi-extensions/ponygirls-pi-search/` in full: this unit puts its parts together.

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.

**Amended by the coordinator on 2026-12-05, after two review rounds** (the text below is the contract as amended):
the text a consumer gives is trusted to be the text it indexed; cancellation is a duty at the waits for the service
and not in every ordering of microtasks; a step's report describes what the step saw; the budget bounds the work
that grows with the corpus, apart from two named places; the two additions to landed interfaces are approved.

## Purpose

The package has the parts of a search by meaning: a store of documents and chunks with ranked word search, a
client of an embedding service bound to a manifest, vectors stored per chunk, and a graph that names the chunks
nearest to a vector. Nothing yet makes vectors for the chunks, answers a query in words by meaning, or joins the
two rankings. This unit does: one object that a Pi extension holds for an index, which embeds in the background
and answers `semantic` and `hybrid` searches. The owner's requirement: "our engine should be hybrid. It [should]
be possible to wire custom embedding model into it."

What can go wrong, in the order of what it costs: an answer ranked by vectors of another model than the query's (a
silent wrong answer); an answer that looks whole while most chunks have no vector yet; text sent to a service that
is not the one the index was bound to; a session stalled or flooded with requests by background work; embeddings
thrown away that were expensive to make.

## The contract

In `nix/pkg/pi-extensions/ponygirls-pi-search/src/semantic/`, exported from the package (names may be improved;
meanings may not):

```ts
export function openSemanticSearch(parts: {
  readonly index: SearchIndex;
  readonly service: EmbeddingService | null;     // null: no embedding service is configured
  readonly texts: TextSource;
  readonly dependencies: SemanticDependencies;   // the clock, and what the graph needs
}): SemanticSearch;

export interface TextSource {
  /** The text of the document that the index holds under `key` with `digest`; null when the consumer cannot give it. */
  text(key: string, digest: string): string | null;
}

export interface SemanticSearch {
  status(): SemanticStatus;
  /** One bounded piece of background work. A failure of the service is recorded in the status, not thrown. */
  step(budget: WorkBudget, signal: AbortSignal): Promise<StepReport>;
  semantic(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  hybrid(query: string, scope: Scope, page: Page, signal: AbortSignal): Promise<RankedPage>;
  close(): void;
}
```

### Which model an index is bound to

- **Adoption.** The first time this object learns the service's manifest (`EmbeddingService.current`), it adopts
  it for its whole life: the index records the manifest and the time, and everything this object embeds and ranks
  is under that manifest's space. The space of an index is the last one adopted.
- **The same manifest as last time**: the stored vectors are used; nothing is embedded again.
- **Another manifest than last time**: the new one is adopted. Chunks are embedded again under it in the
  background; searches use the new space only and count what it lacks. The vectors of other spaces are removed
  when the adopted space lacks no chunk that can be embedded, and not before.
- **Hold.** If, after adoption, the service answers under another identity than the adopted one (the client's
  `stamp` failure), this object holds for the rest of its life: it sends no more texts, and `semantic` and `hybrid`
  are refused with that reason. It replaces nothing. The next object adopts. (Why hold when embedding again is
  cheap: a server swapped by mistake then replaces nothing.)
- **No service** (`service: null`): the status says so; `step` does nothing; `semantic` and `hybrid` are refused
  with that reason. The text half of the index is unaffected.
- **The manifest cannot be learnt** (the service is down, refuses, answers wrongly): the status carries the
  client's failure; `step` tries again after a back-off; `semantic` and `hybrid` are refused with that reason.

### Embedding in the background: `step`

- A step does, in this order and within its budget: learn and adopt the manifest if that is still to do; embed
  chunks that have no vector; let the graph take in stored vectors; remove the vectors of other spaces when the
  rule above allows. The graph lives in memory only (unit S2b2 as landed): it is built again from the stored
  vectors by these steps after every start, and until it holds them all, a page says what it lacks.
- **At most one request to the embedding service per step**, of at most a named number of chunks, whatever the
  client's own bounds are (the client has a call that makes exactly one request). The consumer calls `step`
  again; the report says whether anything is left to do and when the next attempt is allowed. **What a report
  says is what its step saw:** `more: false` means that this step found nothing to embed and nothing for the graph
  to take in. A consumer keeps calling `step` at its own pace for as long as the object is open, because another
  process, or a later `put`, can add work at any time; a page's `pending` and `status()` are computed when asked.
- **The budget** bounds the work of a step that grows with the corpus: reading texts, reading the chunks without
  a vector, and the graph's taking in. Two things are outside it and are named in the README with what they cost:
  the graph's count of its live keys (`campaign.md`, known limits), and the one transaction that proves, before
  the vectors of other spaces are removed, that the adopted space lacks nothing; that proof runs only in a step
  that has such vectors to remove.
- **The text of a chunk comes from the consumer** (`TextSource`), because the index stores none. The consumer is
  this repository's own code (`campaign.md`, section 4): the text it gives for a key and a digest is trusted to be
  the text it indexed under them. One cheap check guards against a consumer's bug, and is not proof of identity:
  cut by the package's chunk rule the text must give exactly the chunks the index holds for that document. The
  package does not compute or compare digests of texts: a digest is the consumer's own name for a text. A
  document whose text is null or does not pass is counted as unavailable and skipped; it does not stop the chunks
  after it from being embedded, in this step or later ones.
- **A vector is stored only for the text it was made from**: `Vectors.put` refuses a chunk whose document changed
  meanwhile; that refusal loses the vectors of that document only, and the new text is embedded by a later step.
- **Back-off.** After a failed request the next one is not made before a time that grows with each failure in a
  row up to a named bound, by the injected clock. The status shows the last failure and that time. A success
  resets it.
- A step never throws for something the service did; it throws for a broken invariant of the package.

### Searching

- **`semantic`** embeds the query with the bound client (one request, made even while the background backs off),
  asks the graph for the nearest chunks in scope, and returns a page of them, best first.
- **`hybrid`** asks both legs for their best (the word search of the store with the same query and scope, and the
  semantic leg) and joins them by reciprocal rank: a chunk's score is the sum, over the legs that returned it, of
  1 / (60 + its rank in that leg), ranks from 1; higher first, equal scores by key, then start. The constant is the
  shared retrieval core's (`CandidatePolicy.reciprocalRankConstant`). A chunk that only one leg returned takes that
  leg's term alone.
- **What was not considered is said.** Every page carries `pending`: how many chunks in scope could not take part
  in the vector ranking, because they have no vector under the adopted space or the graph does not hold it yet.
  A page with `pending` above 0 is a partial answer and says so; a consumer never has to guess.
- **No silent change of mode.** `semantic` and `hybrid` are refused, with a typed reason, when there is no
  service, the manifest is not adopted, this object holds, the query's embedding fails, or (for `hybrid`) the word
  leg refuses the query. `hybrid` never answers with one leg because the other failed.
- **Bounds.** A query has the bound of the word search; a page's `limit` is 1 to 100 and a page lies within a
  named window of each leg's best. A blank query is refused.
- **Cancellation** is the caller's way to stop waiting for the service. A call whose signal is aborted before it
  starts, or while it waits for the service, ends as cancelled, and nothing it learnt from the service after the
  abort is kept. An abort that arrives after the last wait for the service may be too late: the call may complete.
  What a call found out locally before it was cancelled (that a document's text is unavailable, a graph that took
  in vectors) may stay: it is true and would be found again.

### Status and close

- `status()` tells, without any request: whether a service is configured; the adopted manifest and its space;
  how many chunks the index has, how many have a vector, how many the graph holds, how many are unavailable; the
  last failure and the time of the next attempt; whether this object holds, and why.
- `close()` closes the graph; nothing of it is kept.

## What the tests must show

The store and the graph are real (the flake check links the addon). The embedding service is a scripted one that
you write for the tests: it turns a text into a unit vector deterministically, so that texts sharing words are
near; it can fail in each of the client's ways, change its identity, and wait until a test lets it answer. The
clock is controlled.

1. **End to end**: documents are put, steps run until the report says nothing is left; `semantic` ranks the chunk
   nearest in meaning first; `hybrid` returns the join; nothing is pending; a second object over the same index
   embeds nothing (count the service's calls).
2. **`pending` is true**: before any step, half-way, and after documents are added; hits come only from chunks
   that have a vector the graph holds.
3. **The join**: for a constructed case with known ranks in both legs, the order and the scores are those of the
   formula; a chunk in one leg only; ties.
4. **Another manifest**: adopted; chunks embedded again; searches use the new space and count what it lacks; the
   old space's vectors are still there until the new space is complete, and gone after.
5. **Hold**: after the service answers under another identity, no further text is sent (count the calls), both
   searches are refused with that reason, the stored vectors are untouched, and a new object adopts.
6. **Failure and back-off**: no request before the allowed time; the time grows and is bounded; a success resets
   it; `semantic` makes its own attempt during a back-off; a failing manifest request leaves the text half usable.
7. **The text source**: a null text and a text that does not cut into the index's chunks are counted as
   unavailable and do not stop later chunks from being embedded; a document replaced between the reading of its
   text and the storing of its vectors gets no vector of the old text.
8. **One request per step**, of at most the named number of chunks; the budget ends the graph's part of a step.
9. **Refusals**: no service; not adopted; a blank query; a query beyond the bound; the word leg's refusal in
   `hybrid`; a page outside its bounds; a cancelled call.
10. **An index in memory**, and one in a directory closed and opened again without embedding or rebuilding.

Show once that test 2 can fail (for example by counting only chunks without a vector), restore, and say so in the
report. Timing is not asserted. Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/src/semantic/`; tests under the package's `tests/`; one export
  line in the package's entry file; the README (a section on this unit, and its opening sentences).
- Yours where this unit needs it, and no further: in `src/vectors/` a way to read the chunks without a vector
  beyond those already seen in a pass (so that unavailable documents at the front cannot starve the rest), with
  its test; in the store the table that records adoptions.
- Approved after the first review, as additions that change no existing member: `BoundEmbedder.documentsInOneRequest`
  (the one request of a step) and `VectorGraph.nearestHeld` (an answer that ranks no vector the graph does not
  hold). No code outside this package implements those two interfaces.
- Not yours: the meaning or signature of any existing member that the package exports; `flake.nix` (the check
  picks up new test files by itself); every extension; the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
```

Both exit 0.

## Report

At most 600 words: what was built, the commits, the count of tests run, the result of each acceptance command, the
named numbers you chose (chunks per request, the window of a leg, the back-off) with a reason each, every place
where this brief left behaviour open (with the options and the one you took), and what you did not verify.
