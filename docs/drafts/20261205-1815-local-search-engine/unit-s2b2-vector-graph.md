# Unit S2b2: the USearch graph over the stored vectors

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); section 4 of
`docs/drafts/20261205-1815-local-search-engine.md` (the proposal: 4.3 the measurement, 4.5 the owner's decision and
the design under it); `usearch-addon-facts.md` in this directory (what the addon does, established by unit S0); the
README of `nix/pkg/pi-extensions/ponygirls-pi-search/`, above all its part on vectors.

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

## Purpose

The owner decided: "SQLite for text, USearch (HNSW) for the vectors from the start." The vectors are in the store
since unit S2b1 (`openVectors`: `put`, `missing`, `counts`, an exact ranking `exact`, and `read` and `live` for
this unit). This unit builds the approximate search over them: a USearch graph per space that answers "the chunks
nearest to this vector".

What can go wrong here, in the order of what it costs: a hit that is not a chunk of the index now, or not in the
asked scope, or a chunk under another vector than its own (a wrong answer); an answer that silently leaves out
vectors the graph does not hold yet (a partial answer taken for a whole one); a session that stalls because the
graph is being built; a graph file that does not belong to the table it is used with.

## What is fixed

- **The vectors are in SQLite; the graph is derived from them.** Nothing exists only in the graph or its file. A
  graph can always be built again from `Vectors.read`.
- **Settings**, from the measurement of proposal 4.3: inner product over the stored unit vectors, 2-byte floats
  (`f16`), connectivity 32, 256 candidates at insertion, search effort 1,024, `multi: false`. Named constants.
- **Insertion on one thread** (`threads` 1): with more, the addon leaves vectors unreachable (facts file).
- **The graph's key of a vector is the vector's id** in the store. Ids ascend and the id of a committed vector is
  never given to another; the graph reads committed state.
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
  /** Writes the graph to its file when it holds enough more than the file, or when forced. */
  save(force: boolean): Saved;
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
- **Stale keys.** A vector whose document was replaced or removed stays in the graph until `nearest` meets it. When
  the graph holds more keys that are not live than a named share of its size, it is discarded and built again by
  `advance`; until then `nearest` answers from what is there and `lacking` counts the rest.
- **The file** (only for an index in a directory; an index in memory has a graph in memory and no file):
  - It is a cache of the graph for the next start. One file per space, named by the engine with the space's
    number in the store and a generation, inside the index's directory.
  - The store records, per space: the generation that is current, the last vector id that file holds, how many
    keys, and the settings and versions it was built under.
  - **Open:** if the store names a file, the file is there, loads, and has the recorded number of keys and the
    recorded settings, the graph starts from it; otherwise it starts empty and `advance` builds it.
  - **Save:** written under a temporary name, renamed to the name of the next generation, then recorded in the
    store by a compare-and-set against the generation this graph started from or last recorded. If another process
    recorded a generation first, this file is removed and nothing else changes. Files of generations the store no
    longer names are removed; a file that a saver in another process may still be writing is not.
  - **When to save** unforced: when the graph holds at least a named number and a named share more vectors than
    the file. Forced: always, if it holds anything the file does not.
  - Removing the vectors of a space, or a change of versions that removes them, removes the record; the file is
    then one the store does not name.
- **Several processes** each have their own graph in memory, built from the same file and table. A vector put by
  one is added by another's `advance`; a document removed by one disappears from another's answers through the
  check against the table.
- **Transactions.** The graph is not transactional. `advance` and `save` are refused, with a typed error, inside a
  transaction of the index, because they must read committed state; `nearest` inside one answers from the graph as
  it is and checks against the transaction's view.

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
7. **The file**: save, open again, the same answers without a rebuild (count what `advance` adds: nothing); a
   missing file, a file of another size, a record without a file, a file without a record: each starts empty and
   builds; a file the store does not name is removed; two graphs on one index both saving: one generation wins,
   the other's file is gone, both keep answering; the unforced rule saves at its threshold and not before.
8. **Removal of a space** and a change of versions that removes the vectors: the next open builds from nothing and
   never loads the old file.
9. **The addon cannot load**: opening a graph is a typed error, and the text half of the package still works
   (import the package where the addon is not resolvable).
10. **Transactions**: the refusals; `nearest` inside a transaction.

Timing is not asserted; the bound of test 2 is on agreement, not on time. Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/src/graph/`; tests under the package's `tests/`; one export line
  in the package's entry file; the README (a section on the graph); `package.nix` of the package and its two
  entries in `flake.nix`, so that `usearch` resolves from the built package and in its check (the flake package
  `usearch-node`).
- Yours where the graph needs it, and no further: in `src/vectors/` one reading method that gives the chunks of a
  set of vector ids, with its test; the table that records a space's file, beside the vector tables and removed
  with them; in the store an internal way to learn the index's real directory.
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
observed agreement and the bound you set, the named numbers you chose (the small scope, the share of stale keys,
the saving rule) with a reason each, every place where this brief left behaviour open (with the options and the one
you took), and what you did not verify.
