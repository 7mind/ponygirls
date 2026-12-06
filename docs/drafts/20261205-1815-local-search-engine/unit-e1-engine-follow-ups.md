# Unit E1: two follow-ups of the engine (a ranking by any word of a query; a read transaction for a consumer)

Read first: `campaign.md` in this directory (rules with their sources, and in section 4 who is trusted); the README
of `nix/pkg/pi-extensions/ponygirls-pi-search/` in full; then `src/word-tokens.ts`, `src/search-index.ts` and
`src/semantic/semantic.ts`, which you wrote or know. And section 5 of `semantic-check-results.md` in this
directory, which is why the first part exists.

**Base:** the commit your worktree is at after the merge your task message names. Work only in that worktree;
commit there (one commit per finished part); do not push.

## Why

1. **A hybrid search whose word leg is empty for a question.** `SearchIndex.words` returns the chunks that hold
   *every* run of the query. That is right for a lookup. A question written as a sentence has no chunk that holds
   all of its words, so the word leg of `hybrid` returns nothing and `hybrid` is `semantic`: measured on 150
   questions (`semantic-check-results.md`, section 5), the word leg matched no chunk for any of them. The join was
   built to let the two rankings correct each other; as it is, one of them is absent whenever the query is a
   sentence.
2. **Two processes reading one index wait for each other.** A consumer that reads several things in one state of
   the index has only `SearchIndex.transaction`, which takes the database's write lock. The Historian's tool reads
   with it, so two sessions of one project searching at the same moment wait up to the busy timeout. The engine
   has a read transaction inside (`reading`); it is not offered to a consumer.

## What is fixed

**Part 1, the ranking by any word.**

- A second word search beside `words`, which keeps its meaning and its signature:

  ```ts
  /** The chunks in scope that hold at least one of the words the query asks for, best first. */
  anyWords(query: string, scope: Scope, page: Page): WordPage;
  ```

  What "a word the query asks for" is follows the word rule as `words` reads a query: for each run of word
  characters, its words, and its parts where they differ. A chunk matches when it holds any of them. Order: BM25
  as FTS5 computes it for that expression (a chunk with more of the asked words, and with rarer ones, is better),
  then the key, then the start, as in `words`. `total`, the bounds of a page, the refusals (a query without a
  word, a word or a query above its limit, a page outside its bounds) are those of `words`.
- **`hybrid` uses it for its word leg.** Nothing else of `hybrid` changes: the join by reciprocal rank with the
  constant 60, the window of each leg, `pending`, the refusals. A lookup whose words all occur in one chunk still
  has that chunk at the head of the word leg, because BM25 puts a chunk with all the words before one with some.
- No list of stop words, no stemming, no weights that somebody chose: BM25's own treatment of frequent words is
  the only one. (A word that most chunks hold counts for little; that is what the formula is for.)
- **The size of the expression.** A query of 1,024 units can ask for some hundreds of words. An OR over them is
  one FTS5 expression; show in a test that the longest query the bound allows is answered, and say in the README
  what it costs at an index of the size you test.

**Part 2, a read transaction for a consumer.**

- `SearchIndex.read<T>(body: () => T): T` (name it as the store's style suggests): `body` runs in one read
  transaction, sees one state of the index, and may call the reading members (`digestOf`, `counts`,
  `literalCandidates`, `words`, `anyWords`). It takes no write lock: a reader does not wait for another reader, and
  under the store's journal mode not for a writer either (say in the README what the mode gives). A call of a
  writing member inside it is refused with a typed error, not upgraded.
- Nested use follows what the store already does for `transaction` inside `transaction`; say what that is.
- Do not change the Historian extension: its switch to `read` is another unit's line.

## What the tests must show

1. `anyWords`: a chunk with one of three asked words is a hit; a chunk with all three is before a chunk with one;
   a chunk with none is no hit; `total` counts every matching chunk in scope; scope, paging and each refusal as in
   `words`; the longest query of the bound is answered.
2. `words` is unchanged: its existing tests pass untouched.
3. `hybrid` with a question whose words no single chunk holds: the word leg is not empty, and a chunk that the
   vector leg ranks low and the word leg ranks high moves up in the join (a scripted embedder, as in the existing
   tests of the unit). `hybrid` with a lookup whose words one chunk holds: that chunk is first in the word leg.
   Every existing test of `hybrid` either passes untouched or is listed in the report with the requirement that
   changed it (the join's inputs changed; its formula did not).
4. `read`: two connections to one index on disk, one inside `read` and holding it open (a body that calls back
   into the test), the other reading at the same time: the second is not blocked (it returns while the first is
   still inside); a third that writes meanwhile commits, and the first still sees its own state; a writing member
   inside `read` is refused and nothing is written.

Timing is not asserted beyond "returns while the other is inside". Tests must not skip.

## Paths

- Yours: in `nix/pkg/pi-extensions/ponygirls-pi-search/`: `src/word-tokens.ts`, `src/search-index.ts`, the one
  place in `src/semantic/semantic.ts` where the word leg is asked, the entry file's exports, the README, and tests.
- Not yours: the meaning or the signature of anything the package exports today (two extensions use it); the
  extensions; `flake.nix` (the check picks up new test files by itself); the proposal.

## Acceptance (from the worktree's root; everything committed)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
nix build '.#ponygirls-pi-extensions' --no-link
nix build '.#checks.x86_64-linux.ponygirls-context-archive' --no-link
nix build '.#checks.x86_64-linux.ponygirls-historian' --no-link
```

## Report (at most 400 words)

What was built; the commits; the count of tests; the result of each acceptance command; the FTS5 expression that
`anyWords` builds for a query of three runs, one of them a compound (as text); what the longest query costs; which
existing tests of `hybrid` changed and why; what the store's journal mode gives a reader beside a writer; every
place where this brief left behaviour open, with the option you took; and what you did not verify.
