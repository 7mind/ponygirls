# Unit S2b2: the USearch graph over the stored vectors

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); section 4 of
`docs/drafts/20261205-1815-local-search-engine.md` (the proposal: 4.3 the measurement, 4.5 the owner's decision and
the design under it); `usearch-addon-facts.md` in this directory (what the addon does, established by unit S0); the
README of `nix/pkg/pi-extensions/ponygirls-pi-search/`, above all its part on vectors.

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

**Narrowed by the coordinator on 2026-12-05, after two review rounds** (the text below is the contract as
narrowed). Nine of the fourteen blocking findings of the two rounds were about the graph's file: which file a
record names, what a save may remove, what a reopened graph may trust. No slow start has been observed that the
file would cure. So the file is split off: **the graph lives in memory only and is built from the table at each
start.** Two things follow and are new: a vector's id is live once (the store gives a vector that becomes live
again a new id), so that the graph never has to look below the last id it took in; and the rule on stale keys is
a plain count.

## Purpose

The owner decided: "SQLite for text, USearch (HNSW) for the vectors from the start." The vectors are in the store
since unit S2b1 (`openVectors`: `put`, `missing`, `counts`, an exact ranking `exact`, and `read` and `live` for
this unit). This unit builds the approximate search over them: a USearch graph per space that answers "the chunks
nearest to this vector".

What can go wrong here, in the order of what it costs: a hit that is not a chunk of the index now, or not in the
asked scope, or a chunk under another vector than its own (a wrong answer); an answer that silently leaves out
vectors the graph does not hold yet (a partial answer taken for a whole one); a session that stalls because the
graph is being built.

## What is fixed

- **The vectors are in SQLite; the graph is derived from them and lives in memory only.** Nothing exists only in
  the graph, and nothing of it is written to disk: each process builds its graph from `Vectors.read` by `advance`.
  At about 2 ms a vector (facts file) that is seconds for a project's journal and three to four minutes of bounded
  slices for the largest session measured; until it is done, `lacking` says what is not in the graph. A file that
  keeps the graph between starts is a later unit, if a start is ever observed to be too slow.
- **Settings**, from the measurement of proposal 4.3: inner product over the stored unit vectors, 2-byte floats
  (`f16`), connectivity 32, 256 candidates at insertion, search effort 1,024, `multi: false`. Named constants.
- **Insertion on one thread** (`threads` 1): with more, the addon leaves vectors unreachable (facts file).
- **The graph's key of a vector is the vector's id** in the store. Ids ascend and the id of a committed vector is
  never given to another; the graph reads committed state.
- **An id is live once.** A vector that stopped being live (its document was replaced or removed, or the text
  half was emptied by a change of versions) never becomes live again under the same id: when a document is put
  again with the digest that kept vectors belong to, the store gives those vectors new ids in that transaction.
  So everything live that the graph does not hold has an id above the last one it took in, and the graph keeps
  no list of ids to come back to. (This is a change of the store, in `src/vectors/` and where the store puts a
  document; it is yours for this unit.)
- **`exactSearch` of the addon is not used** (facts file: it reads a typed-array view from the start of its
  buffer). The exact ranking is `Vectors.exact`.
- **The addon is loaded when a graph is opened, not when the package is imported.** A consumer that uses only the
  text half must work where the addon cannot load. A graph that cannot load the addon is a typed error.

## The contract

In `nix/pkg/pi-extensions/ponygirls-pi-search/src/graph/`, exported from the package (names may be improved;
meanings may not):

```ts
export function openVectorGraph(index: SearchIndex, vectors: Vectors, dependencies: GraphDependencies): VectorGraph;

export interface VectorGraph {
  /** Adds to the graph the stored vectors it does not hold yet, in the order of their ids, until the budget ends.
   *  Returns how many live vectors of the space the graph still lacks. */
  advance(budget: WorkBudget): number;
  /** The `k` chunks in scope nearest to `query`. `lacking`: how many live vectors in scope were not considered
   *  because the graph does not hold them yet. `method`: how the answer was made. */
  nearest(query: Float32Array, k: number, scope: Scope): Nearest;
  /** Of the `k` nearest by `Vectors.exact` for each query, the share that `nearest` returns: the graph measured. */
  agreement(queries: readonly Float32Array[], k: number): number;
  close(): void;
}
export interface Nearest {
  readonly hits: readonly VectorHit[];
  readonly lacking: number;
  readonly method: 'graph' | 'exact';
}
```

- **`GraphDependencies`**: what the graph touches outside the store and the addon, passed in: the clock that a
  budget is measured with, and whatever else it needs. No module-level state.
- **A hit** is a chunk of the index now, in the asked scope, with the score of its own stored vector against the
  normalised query (the dot product, as `exact` gives it); higher first, equal scores by key, then start. Whatever
  the graph returns is checked against the table before it is handed out: a key whose vector is no longer live is
  dropped, and is taken out of the graph. The query is checked and normalised as `exact` does it. `k` is 1 to 100.
- **Scope.** The addon cannot filter. For a scope of keys the graph is asked for more than `k` and what is outside
  the scope is dropped; while too few are left and the graph has more, it is asked for more. A scope with at most a
  named number of live vectors is ranked by `Vectors.exact` instead, and the answer says `method: 'exact'`; then
  nothing is lacking. Scope `all` is always answered by the graph.
- **`lacking` is true.** `nearest` never does unbounded work to catch up: it answers from what the graph holds and
  counts the live vectors in scope that it does not hold. An empty graph answers no hits and counts all of them.
- **`advance`** reads the vectors after the last id the graph holds, adds them, and stops when the budget ends (a
  number of vectors and a time, the time by the injected clock). It is the only thing that grows the graph.
- **Stale keys.** A vector that is no longer live stays in the graph until `nearest` meets it and takes it out.
  They cost room in the graph's answers, not correctness. `advance` counts them plainly: the keys the graph holds,
  less the live vectors of the space with an id up to the last one taken in (one count in the store, no vectors
  read). When that is more than a named share of what the graph holds, the graph is discarded and built again by
  `advance` from the first id; until it is built, `lacking` counts the rest.
- **Several processes** each have their own graph in memory, built from the same table. A vector put by one is
  added by another's `advance`; a document removed by one disappears from another's answers through the check
  against the table.
- **Transactions.** The graph is not transactional. `advance` is refused, with a typed error, inside a transaction
  of the index, because it must read committed state; `nearest` inside one answers from the graph as it is and
  checks against the transaction's view.

## What the tests must show

The addon is real in the tests (the flake check links it). Vectors are seeded and clustered, so that the graph has
something to get wrong.

1. **Every hit is right**: over seeded vectors and queries, each hit is a live chunk in scope and its score is the
   dot product of its own stored vector with the normalised query (compare with `Vectors.exact`'s scores for the
   same chunks). Show once that this test can fail (for example by skipping the check against the table after a
   document is replaced), restore, and say so in the report.
2. **The graph measured**: `agreement` over a few hundred queries at the fixed settings, for at least one corpus
   of several thousand vectors, is at or above a bound that you set a few points under what you observed; report
   the observed value. Insertion is on one thread, so the value is the same at every run.
3. **`lacking`**: an empty graph; a graph advanced half-way; after `advance` to the end it is 0; vectors put after
   that are lacking until the next `advance`.
4. **`advance` and its budget**: it stops at the number and at the time (a controlled clock), resumes where it
   stopped, and adds each vector once.
5. **Scope**: a scope of keys returns only chunks of those keys and still `k` of them when the scope has `k`; a
   small scope is answered exactly and says so; scope `all` says `graph`.
6. **Replaced and removed documents**: never among the hits, in the process that removed them and in another
   graph opened on the same index; the rebuild when stale keys pass their share.
7. **An id is live once**: an index emptied by a change of its text versions, then documents put again with
   their digests: their vectors have new ids, above every id given before; a graph that was built before
   takes them in by `advance` alone and never answers with the old ids; the vectors' values are unchanged.
8. **A graph built again in another process or after `close`**: the same answers as the first, from the table
   alone; removal of a space, and a change of versions that removes the vectors, leave a graph that answers
   nothing and lacks nothing until vectors are put.
9. **The addon cannot load**: opening a graph is a typed error, and the text half of the package still works
   (import the package where the addon is not resolvable).
10. **Transactions**: the refusals; `nearest` inside a transaction.

Timing is not asserted; the bound of test 2 is on agreement, not on time. Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/src/graph/`; tests under the package's `tests/`; one export line
  in the package's entry file; the README (a section on the graph); `package.nix` of the package and its two
  entries in `flake.nix`, so that `usearch` resolves from the built package and in its check (the flake package
  `usearch-node`).
- Yours where the graph needs it, and no further: in `src/vectors/` what the graph reads (the chunks of a set of
  vector ids; the count of live vectors up to an id), with tests; in `src/vectors/` and where the store puts a
  document, the new ids of vectors that become live again, with its tests. No table for the graph, no file, no
  way to learn the index's directory.
- Not yours: the meaning or signature of anything the package exports today; `src/embedding/` (another unit works
  there now); every extension; the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.usearch-node' --no-link
```

All exit 0.

## Report

At most 600 words: what was built, the commits, the count of tests run, the result of each acceptance command, the
observed agreement and the bound you set, the named numbers you chose (the small scope, the share of stale keys)
with a reason each, every place where this brief left behaviour open (with the options and the one
you took), and what you did not verify.
