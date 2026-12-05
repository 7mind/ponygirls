# Unit S2b1: vectors in the store, and the exact vector search

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit); sections 4.5, 5 and 6
of `docs/drafts/20261205-1815-local-search-engine.md` (the proposal); the README of
`nix/pkg/pi-extensions/ponygirls-pi-search/` (the package as built).

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

**Amended by the coordinator on 2026-12-05, after two review rounds** (the text below is the contract as amended):
a chunk is named with its document's digest, so that a vector cannot be stored for a text that replaced the one it
was made from; the rule on ids is stated for committed vectors, and no call is refused for being inside a
transaction.

## Purpose

The engine's semantic search ranks chunks by the nearness of their embedding vectors to a query's vector. This unit
gives the vectors a home in the store and an exact way to rank them. The approximate index the owner chose
(USearch, HNSW) is the next unit: it is built from what this unit stores and is measured against this unit's exact
ranking. So two properties matter most here: a vector is never served for a text it was not made from, and the
exact ranking is exact.

Embedding is the expensive part of semantic search (the largest session on this host would take between 40 minutes
and 2 hours to embed, proposal 3.4). Stored vectors must therefore survive everything that does not invalidate
them.

## The contract

In `nix/pkg/pi-extensions/ponygirls-pi-search/src/vectors/`, exported from the package (names may be improved;
meanings may not):

```ts
export interface VectorSpace { readonly id: string; readonly dimensions: number }   // id: the embedding space's id
export interface ChunkRef { readonly key: string; readonly digest: string; readonly start: number; readonly length: number }
export interface StoredVector { readonly id: number; readonly chunk: ChunkRef; readonly vector: Float32Array }
export interface VectorHit { readonly chunk: ChunkRef; readonly score: number }

export function openVectors(index: SearchIndex, space: VectorSpace): Vectors;
export function vectorSpaces(index: SearchIndex): readonly { readonly space: VectorSpace; readonly vectors: number }[];
export function dropVectorSpace(index: SearchIndex, spaceId: string): void;

export interface Vectors {
  readonly space: VectorSpace;
  /** Chunks of the index that have no vector in this space, by document and start. */
  missing(limit: number): readonly ChunkRef[];
  /** Stores one vector for each chunk named; all of them or none. */
  put(vectors: readonly { readonly chunk: ChunkRef; readonly vector: Float32Array }[]): void;
  counts(scope: Scope): { readonly chunks: number; readonly withVector: number };
  /** The `k` chunks in scope nearest to `query` by cosine. Exact: every vector in scope is compared. */
  exact(query: Float32Array, k: number, scope: Scope): readonly VectorHit[];
  /** The stored vectors of live chunks with an id above `afterId`, ids ascending: what a graph index is built from. */
  read(afterId: number, limit: number): readonly StoredVector[];
  /** Of `ids`, those that are still the vector of a chunk of the index. */
  live(ids: readonly number[]): ReadonlySet<number>;
}
```

- **What a vector belongs to.** A vector is stored for a space, a document's key and digest, and a chunk's start
  and length. It is *live* while the index has a document of that key with that digest and a chunk of that start
  and length. Only live vectors are counted, ranked, read or reported; nothing a caller can observe comes from a
  vector that is not live.
- **`put`** refuses, with a typed reason and storing nothing: a vector whose length is not the space's dimensions;
  a component that is not finite; a zero vector; a chunk that is not a chunk of the index now, by key, digest, start
  and length together (the document changed while its text was being embedded, even to a text with a chunk of the
  same start and length); more vectors in one call than a named bound. A chunk that already has a
  vector in the space gets the new one.
- **The stored form.** Each vector is normalised to unit length and stored as 2-byte floats. `read` and `exact`
  work from that stored form, so a vector read back is the stored one, not the one given. A vector's `id` is
  assigned once, ascending, and the id of a committed vector is never given to another vector, also across a change
  of versions that removes the vectors. Every call takes part in the caller's transaction like the rest of the
  store; what a transaction sees of its own writes, ids included, is undone with it when it aborts, so a caller
  that keeps an id reads it from committed state.
- **`exact`** normalises the query (and refuses one that `put` would refuse), compares it with every live vector in
  scope by their dot product, and returns the `k` best with their scores, higher first; equal scores by key, then
  start. `k` is 1 to 100. It reads the vectors in pages, so that its memory does not grow with the scope.
- **A space** is named by its id and has one number of dimensions; opening a known id with another number is
  refused. Spaces do not see each other's vectors. `dropVectorSpace` removes a space's vectors.
- **When a document goes, its vectors go**: replacing a document (`put` with another digest) and `remove` delete the
  vectors of what they replace, in the same transaction.
- **Vectors survive what does not invalidate them.** The vectors have their own version, of their stored form and
  of the chunk rule. An index whose text versions differ is emptied as before and keeps its vectors; when the
  consumer puts a document again with the same digest, that document's vectors are live again and are not
  `missing`. A change of the chunk rule or of the vectors' stored form removes the vectors. An index made before
  this unit gains the vector tables when it is opened and loses nothing.
- **Scope**, transactions and several connections to one index: as the rest of the store.

No approximate index, no file beside the database, no embedding and no model in this unit.

## What the tests must show

Run the cases against an index in a directory and one in memory.

1. **`exact` is exact**: over seeded random unit vectors (several hundred to several thousand, 8 to 768
   dimensions) the hits equal those of a plain loop written in the test, which compares the query with every
   vector in its stored form; with equal vectors present, the order of ties is the stated one. Show once that this
   test can fail (for example by leaving the last page out), restore, and say so in the report.
2. **A vector is never served for another text**: after a document is replaced, its old vectors are neither
   counted, ranked nor read, and its new chunks are `missing`; the same after `remove`.
3. **`put`**: each refusal stores nothing of its call; a second vector for a chunk replaces the first; `missing`
   shrinks by exactly what was put.
4. **Survival**: an index opened again under other text versions keeps its vectors; after the same documents are
   put again nothing is `missing` and `exact` answers as before; a document put again with another text has lost
   its vectors; another chunk-rule version removes all vectors; an index of the store's earlier form gains the
   tables and keeps its text index.
5. **Spaces**: two spaces over one index; dimensions that disagree are refused; `dropVectorSpace` leaves the other
   space whole.
6. **Scope**: all, a set of keys, a set of 20,000 keys; a scope spanning several pages of `exact`.
7. **Two connections**: vectors put through one are ranked through the other.
8. **`read` and `live`**: ids ascend and are not reused after a deletion; `live` drops the ids of replaced and
   removed documents.

Timing is not asserted. Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/src/vectors/`; the store's own files where replacement,
  removal and the versions must change; tests under the package's `tests/`; one export line in the package's entry
  file; the README (a section on vectors, and the store's part on versions).
- Not yours: `src/embedding/` and its tests (another unit works there now); `flake.nix` (the check picks up new
  test files by itself); every extension; the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
```

Both exit 0.

## Report

At most 500 words: what was built, the commits, the count of tests run, the result of each acceptance command, every
place where this brief left behaviour open (with the options and the one you took), and what you did not verify.
