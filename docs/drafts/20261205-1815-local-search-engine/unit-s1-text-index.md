# Unit S1: the package `@ponygirls/pi-search` with its text indices

Read first: `campaign.md` in this directory (rules with their sources; they bind this unit), then sections 3.4, 6
and 7 of `docs/drafts/20261205-1815-local-search-engine.md` (the proposal).

**Base:** the commit your worktree starts from. Work only in that worktree; commit there (one commit per finished
part); do not push.

**Amended by the coordinator on 2026-12-05, after two review rounds** (the text below is the contract as amended):
an index is opened by its directory, and privacy is the directory's; the requirement that no copy of a text can be
recovered from the index is withdrawn, because no inverted index can meet it; a query and a literal have a bound.
**And after the final check:** the privacy check is stated as what it is (owner and mode bits; no access-control
lists); a created directory is set to 0700; a real path that is not valid UTF-8 is refused; versions count from
landed code.

## Purpose

Two Pi extensions will search local text through one engine: the context archive (`context_recall`, which today
scans every archived tool result at each call) and Historian (which has no tool). This unit builds the engine's
text half: a store that indexes documents without keeping their text, names the documents that can contain a
literal, and ranks chunks by words. Vectors, embedding and the tools come in later units and are not yours.

The cost of an error here is a model-facing tool that silently misses text it should find. Nobody will read this
code line by line: the tests are what stands between a defect and that outcome.

## Facts already established (use them; do not establish them again)

- The Node the extensions run in is v24.22.3 with SQLite 3.54.0 built in (`node:sqlite`), FTS5 included. The
  trigram tokenizer with `case_sensitive 1` works and tells `Drawer 123` from `drawer 123`.
- `scripts/experiments/local-search/index-probe.mjs` built, on two real session files, a contentless FTS5 table
  with `tokenize='trigram case_sensitive 1'` and `detail=none`, asked it for the rows holding every trigram of a
  literal (an `AND` of quoted trigrams) and searched only those rows' texts: it found exactly the occurrences a full
  scan found. Sizes and times are in the proposal, 3.4. Read the script; it is the starting point, not the design.
- A sibling package to copy the shape of: `nix/pkg/pi-extensions/ponygirls-pi-settings/` (its `package.json`,
  `package.nix`, the two `tsconfig` files, `tests/*.test.ts` run by `node --test`, and its entries in `flake.nix`:
  `packages.<system>.ponygirls-pi-settings` and `checks.<system>.ponygirls-pi-settings`).
- The word rule exists in Scala: `chronicle/server/src/main/scala/chronicle/WordRule.scala` with
  `TextFold.scala` beside it, specified in `docs/drafts/20261204-2000-chronicle-word-search-spec.md`, section 2
  (R1 to R3).

## The contract

A package `nix/pkg/pi-extensions/ponygirls-pi-search/`, name `@ponygirls/pi-search`, TypeScript, using only modules
built into Node. Its exported interface (names may be improved; meanings may not):

```ts
export function openSearchIndex(options: { readonly directory: string | null }): SearchIndex;   // null: in memory

export interface SearchIndex {
  /** Indexes `text` under `key`. Same key and digest as held: nothing happens. Another digest: the document's
   *  entries are replaced. The text itself is not stored. */
  put(document: { readonly key: string; readonly digest: string; readonly text: string }): void;
  digestOf(key: string): string | null;
  remove(key: string): boolean;
  counts(): { readonly documents: number; readonly chunks: number };
  literalCandidates(literal: string, scope: Scope): Candidates;
  words(query: string, scope: Scope, page: { readonly limit: number; readonly offset: number }): WordPage;
  transaction<T>(body: () => T): T;
  close(): void;
}
export type Scope = { readonly kind: 'all' } | { readonly kind: 'keys'; readonly keys: ReadonlySet<string> };
export type Candidates =
  | { readonly kind: 'narrowed'; readonly keys: ReadonlySet<string> }
  | { readonly kind: 'unnarrowed' };                    // the index can exclude no document for this literal
export interface WordPage { readonly hits: readonly WordHit[]; readonly total: number }
export interface WordHit { readonly key: string; readonly start: number; readonly length: number; readonly score: number }
```

**Documents.** `key` is the consumer's name of a text and `digest` the consumer's digest of it; the engine treats
both as opaque, bounded strings and never computes a digest. Text is any JavaScript string, including one with
unpaired surrogates, U+0000 and other control characters.

**The index holds no document as such.** No table stores a text (the FTS5 tables are contentless), and nothing in
the engine reads a text back from the index. What it does store, which trigrams a document has and which words a
chunk has and how often, lets a reader of its files reconstruct much of a text and a short text completely. That
is accepted and said in the README: the index is as private as the text, and its privacy is that of its directory
(below), not of its representation. No mechanism exists to make a text harder to reconstruct.

**Chunks.** A document's text is cut into chunks that cover it without gap or overlap, each at most 2,048 bytes of
UTF-8, never inside a surrogate pair. A cut is made at the last possible place of the first kind that exists within
the limit: after a line feed; after white space; between a word character and a non-word character; between two
code points. `start` and `length` of a chunk are in UTF-16 units of the document's text. An empty text has no chunk.

**`literalCandidates`.** Postcondition, the one that matters most: every indexed document in scope whose text
contains `literal` (as `String.prototype.includes` decides, by UTF-16 units) is among `keys`, or the answer is
`unnarrowed`. Documents that do not contain it may be among `keys`; the consumer searches the texts it gets. The
answer is `unnarrowed` whenever the trigram index cannot guarantee the postcondition: a literal of fewer than three
code points, a literal with an unpaired surrogate, a literal of more than `MAX_LITERAL_UNITS` (1,024) UTF-16 units,
and any other case you find. If some texts cannot be indexed
faithfully (find out whether U+0000 or anything else is such a case), such documents are always among `keys`. The
implementation is a contentless FTS5 table, tokenizer `trigram case_sensitive 1`, `detail=none`, one row a document.

**The word rule** is a port of `WordRule` and `TextFold`: a word character is a code point that is Alphabetic or of
general category Nd; the words of a text are the longest runs of word characters of its fold; `spaced` puts a space
at each change of case as R3 defines. The index and the query use the same functions, which is what correctness
needs; equality with the JVM's tables for every code point is not required, but the examples of the specification's
section 2 hold (`deploy/team-services/gateway_deploy.py`, `sha256`, `k8s`, `e907de146`, `v2`, `archiveIndex`,
`sha256Sum`, `HTTPServer`, `cafe` U+0301 `s`). State in the README where your fold differs from `TextFold`.

**The word index.** One row a chunk in a contentless FTS5 table. A chunk's tokens are the words of the chunk and the
words of its `spaced` form. The engine, not FTS5, decides what a token is: tokens reach FTS5 in an encoding that its
tokenizer cannot split or drop (for example each token as the hexadecimal digits of its UTF-8 bytes under the
`ascii` tokenizer), so that no script is lost to the tokenizer's own tables. A word longer than a named limit is not
indexed. No stemming and no stop words.

**`words`.** For each longest run of word characters in the query (as written, before the fold): the run's words,
and the words of its `spaced` form. Where the two lists differ the run is asked as "all of the first, or all of the
second"; otherwise as all of them. All runs of the query are required. A hit is a chunk; `score` is FTS5's BM25 with
the sign turned so that a higher score is better; equal scores are ordered by key, then start. `total` is the number
of chunks in scope that match. `limit` is 1 to 100. A query without a word character, a query word above the limit,
a query of more than `MAX_QUERY_UNITS` (1,024) UTF-16 units and a page outside its bounds are refused with a typed
error that names the reason; they are never answered with an empty page. Within that bound every query is answered:
the number of its runs has no further limit.

A consequence that is accepted and said in the README: a chunk is folded as a whole and a query run alone, so where
the fold depends on what follows a letter (a capital sigma before a case-ignorable character and a letter), a query
that is the text does not find the text.

**Scope** restricts both searches to the documents whose keys it lists. A scope may hold tens of thousands of keys.

**The directory.** An index on disk is a directory that the engine owns: it creates the directory with mode 0700
if it is absent, takes its real path (`realpath`, so that symbolic links and `..` mean what the operating system
says), and keeps its database under a name of its own choosing inside. The path that reaches SQLite is therefore
absolute and never one of SQLite's special names. A directory the engine creates is set to mode 0700 whatever the
process's umask. A directory that is not the user's own, or whose mode bits let its group or others read, write
or enter it, is refused with a typed error and left unchanged; so is a directory whose real path is not valid
UTF-8, since a JavaScript string cannot name it. That check of owner and mode bits is the index's privacy against
other users of the host, and its whole extent: the engine checks and changes no mode of a file inside; it does not
examine access-control lists, which only the owner can grant; and it does not defend against the user's own
processes. The README says so.

Several processes may open one index; every mutating call is one transaction unless it runs inside `transaction`,
which groups calls into one. The index records the version of its format, of the word rule and of the chunk rule;
an index of other versions is emptied and starts again (it is derived data: the consumer puts its documents again).
The versions are those of landed code: a change of what is stored raises one once this unit has landed; the
candidates of this unit's review rounds were never released and need none.
Later units add tables for vectors: leave room by versioning, build nothing for them now.

## What the tests must show

Run the same contract cases against an index in a file and one in memory.

1. **Literal search loses nothing.** Over generated documents and literals from a seeded generator (ASCII,
   punctuation, the characters JSON escapes, white space and line ends, CJK, combining marks, code points above
   U+FFFF, unpaired surrogates, U+0000 and other controls; literals taken from inside documents and literals that
   occur nowhere): whenever a document contains the literal, it is a candidate or the answer is `unnarrowed`. And
   the index does narrow: for ordinary literals of three or more code points the answer is `narrowed` and leaves
   documents out. Show once that this test can fail (for example with the scope filter or one trigram dropped),
   then restore; report that you did, without leaving a test of the test.
2. **Chunks**: cover the text exactly, respect the byte limit, never split a surrogate pair, and prefer the cuts in
   the stated order.
3. **Words**: every hit holds what the query requires and every chunk that holds it is counted in `total`; the
   compound and its parts (`HTTPServer` found by `server`, by `http server` and by `httpserver`; `archive index`
   not found by `archiveindex` unless the text has the compound); pages are consecutive slices of one ordering; the
   refusals.
4. **Scope** for both searches, including a scope of 20,000 keys.
5. **The store**: `put` twice with one digest changes nothing; another digest replaces; `remove`; close and open
   again; an index of another version starts empty; two connections to one index, one writing and one reading.
   **The directory**: a new one has mode 0700; one that its group or others can read, write or enter is refused
   and left unchanged; a path through a symbolic link followed by `..` opens the directory the operating system
   names; a directory named like one of SQLite's special names (`:memory:`, `file:name?mode=memory`) holds an
   index that is there when opened again.
6. **The word rule** on the specification's examples.
7. **The bounds**: a query and a literal at their bound are answered; one unit above, the query is refused with
   its reason and the literal is `unnarrowed`.

Timing is not asserted anywhere. Tests must not skip.

## Paths

- Yours: `nix/pkg/pi-extensions/ponygirls-pi-search/` (with a `README.md` that states the contract as built and its
  limits); in `flake.nix` only the entries `packages.<system>.ponygirls-pi-search` and
  `checks.<system>.ponygirls-pi-search`, in the style of `ponygirls-pi-settings`.
- Not yours: everything else, in particular `nix/pkg/pi-extensions/package.nix` (no extension links the package
  yet), the two extensions, and the proposal.

## Acceptance (from the worktree's root; stage new files first with `git add -N`)

```bash
nix build '.#ponygirls-pi-search' --no-link
nix build '.#checks.x86_64-linux.ponygirls-pi-search' --no-link
```

Both exit 0, with the tree committed. The check type-checks the sources and the tests and runs every test.

## Report

At most 600 words: what was built, the commits, the count of tests run, the result of each acceptance command, the
list of every place where this brief left behaviour open (with the options and the one you took), where your fold
differs from `TextFold`, what FTS5 could not index faithfully, and what you did not verify.
