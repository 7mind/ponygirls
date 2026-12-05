# @ponygirls/pi-search

The text half of the local search engine of the Pi extensions
(`docs/drafts/20261205-1815-local-search-engine.md`, section 6): a SQLite index (`node:sqlite`, FTS5) that names the
documents that can contain a literal and ranks chunks by words. It stores no text, and it is as private as the text
it indexes. It depends on Node's own modules only. Vectors, embedding and the tools are not here.

```ts
import { openSearchIndex } from '@ponygirls/pi-search';

const index = openSearchIndex({ directory: '/path/to/session.jsonl.search' });   // directory: null: in memory
index.put({ key: 'entry-17', digest: sha256OfText, text });
index.literalCandidates('Drawer 123', { kind: 'all' });             // { kind: 'narrowed', keys } or { kind: 'unnarrowed' }
index.words('HTTPServer restart', { kind: 'keys', keys }, { limit: 10, offset: 0 });   // { hits, total }
index.close();
```

## The contract as built

**Documents.** `put` indexes `text` under `key`. The same key with the digest held does nothing, whatever the text
is; another digest replaces the document's entries. The engine never computes a digest. `digestOf`, `remove` (whether
a document was removed) and `counts` (documents and chunks) read and change the same store. A text is any JavaScript
string. A key and a digest are well-formed strings without U+0000 of at most 1,024 UTF-16 units
(`MAX_NAME_UNITS`); another one is refused (`name-not-storable`), because SQLite would store an unpaired surrogate as
U+FFFD and so two keys as one. Such a key in a scope, in `digestOf` or in `remove` names no document.

**The index holds no document as such.** No table stores a text (the two FTS5 tables are contentless; the other
tables hold keys, digests and positions), and nothing in the engine reads a text back from the index. What it does
store is, of every document, which trigrams it has, and, of every chunk, its folded words with their places in the
row. A reader of its files can reconstruct much of a text from that, and a short text completely. The index is as
private as the text, and its privacy is that of its directory (below).

**Chunks.** A text is cut into chunks that cover it without gap or overlap, each at most 2,048 bytes of UTF-8
(`MAX_CHUNK_BYTES`; an unpaired surrogate counts three), none ending inside a surrogate pair. Where the rest of the
text does not fit, the cut is the last possible place of the first kind that exists within the limit: after a line
feed; after a white space character (the Unicode property White_Space); between a word character and a code point
that is none, in either order; between two code points. An empty text has no chunk. `start` and `length` of a hit
are in UTF-16 units of the document's text.

**`literalCandidates(literal, scope)`.** Every indexed document in scope whose text contains the literal
(`String.prototype.includes`) is among `keys`, or the answer is `unnarrowed`. Documents that do not contain it may be
among `keys`: the consumer searches the texts it gets. The answer is `unnarrowed` for a literal of fewer than three
code points, for a literal with an unpaired surrogate (it may be half of a pair in a document, and part of another
code point there) and for a literal of more than 1,024 UTF-16 units (`MAX_LITERAL_UNITS`). The table is FTS5,
`trigram case_sensitive 1`, `detail=none`, one row a document; the literal is asked as the conjunction of its
trigrams.

**The word rule** (`wordCharacter`, `runs`, `fold`, `words`, `spaced`, `parts`) is the port of `chronicle.WordRule`:
a word character is a code point that is Alphabetic or of general category Nd; `spaced` puts a space after a small
letter or a digit before a capital, and before the last of several capitals that a small letter follows; the parts
of a text are the words of its spaced form. The words of a text are the longest runs of word characters of its fold,
and the fold is taken of the whole text. The index and the query cut text with these functions and no others.

**The word index** has one row a chunk: the words of the chunk, then the words of its spaced form (`HTTPServer`
gives `httpserver`, `http`, `server`; a word that no change of case touches is there twice). The fold is taken of
the whole chunk and of the whole spaced chunk. A word reaches FTS5 as the hexadecimal digits of its UTF-8 bytes
under the `ascii` tokenizer, which can neither split nor drop such a token. A word of more than 255 bytes of UTF-8
(`MAX_WORD_BYTES`) is not indexed. No stemming, no stop words.

**`words(query, scope, page)`.** Each longest run of word characters of the query, as written, is required: all of
its words, or, where its parts are other words, all of its words or all of its parts. A run is folded on its own. A
hit is a chunk; `score` is FTS5's BM25 with the sign turned, so higher is better; equal scores are ordered by key (by
code point), then by start. `total` is the number of chunks in scope that match. A `SearchRefusal` with its `reason`
is thrown, and no page returned, for: a query of more than 1,024 UTF-16 units (`query-too-long`, `MAX_QUERY_UNITS`);
a query without a word character (`no-word`); a query word above the limit (`word-too-long`); a limit that is not a
whole number from 1 to 100 (`limit-out-of-range`); an offset that is not a whole number from 0
(`offset-out-of-range`); an offset above 0 that is not below the total (`offset-beyond-total`). So an empty page has
one meaning: no chunk in scope matches. Within the bound every query is answered, however many runs it has.

**Scope** restricts both searches to the documents whose keys it lists, inside SQLite. An `unnarrowed` answer
stays `unnarrowed` under a scope.

**The directory.** An index on disk is a directory that the engine owns. `openSearchIndex` creates it where there
is none (its parent must exist) and sets the directory it created to mode 0700, whatever the process's umask. It
takes the directory's real path as the operating system resolves it (symbolic links and `..` included) and keeps its
database in a file of a fixed name inside. A real path that is not valid UTF-8 cannot be named by a JavaScript
string and is refused with `IndexDirectoryNotNameable`. A directory may have any other name: only `directory: null`
is memory.

**Privacy** is one check of the directory's owner and mode bits. A directory that is not the user's own, or whose
mode lets its group or others read, write or enter it, is refused with `IndexDirectoryNotPrivate` and left as it
is; the mode of a directory that already existed is never changed. This protects the index against other users of
the host by owner and mode bits, and by nothing more: access-control lists are not examined, no file inside the
directory is checked or changed, and the user's own processes are not defended against.

Several connections and processes may open one index (WAL). Every call is one transaction, a mutating one a write
transaction; `transaction(body)` makes the calls of `body` one transaction that takes effect as a whole or, when
`body` throws, not at all. A call waits up to five seconds for another connection's write transaction and then fails
with SQLite's error. The index records the version of its format, of the word rule and of the chunk rule. Opening an
index of other versions empties it; the consumer puts its documents again. A connection whose index was emptied by a
process of other versions fails each call with `IndexVersionChanged`. A database without a version record is not
touched: opening it fails.

## Where the fold differs from `TextFold`

The fold is the same rule: the lowercase of the Unicode Standard without a language, U+0130 to two code points, a
capital sigma to the final small sigma under Final_Sigma. It is computed by `String.prototype.toLowerCase`, and the
classes are the `\p{…}` classes of the same ICU, so **the tables are those of the running Node**, not of the JVM.
Node 24.22.3 has Unicode 17.0, where Chronicle's JDK has 16.0: 148,191 word characters against 143,519, and 1,488
code points that do not fold to themselves against 1,460. A Node of another Unicode version changes the rule
without changing the recorded version of the word rule.

## What FTS5 does not index as it is

- **U+0000.** The trigram tokenizer skips it in a text (`ab`, U+0000, `cd` is indexed as `abcd`), and a MATCH
  expression ends at it.
- **An unpaired surrogate.** SQLite's text is UTF-8; Node hands it over as U+FFFD.

Both are written as U+FFFD before a text is indexed and before a literal is asked. The replacement is code point by
code point, so a text that contains a literal still contains it afterwards: such a document can become a candidate
for a literal it does not contain, never the reverse. No document has to be a candidate for every literal. The
generated test found no other code point that is lost (noncharacters, controls, U+FEFF, private use and code points
above U+FFFF are among its characters).

## Limits

- **A capital sigma is folded by its surroundings**, and those of a chunk are not those of a query's run. The chunk
  `ΟΔΟΣ.Name` has the words `οδοσ`, `name`: a cased letter follows the sigma past the full stop. The query run
  `ΟΔΟΣ` is folded on its own to `οδος`. So the query `ΟΔΟΣ.Name` does not find the text `ΟΔΟΣ.Name`; the query
  `οδοσ` does. A sigma beside a chunk's edge is folded without what the next chunk holds.
- A query and a literal are bounded because FTS5 parses a query in time that grows with the square of its terms.
  Within the bound a query can still be slow: one of 512 one-letter runs that most chunks hold took 1.6 s on 19,000
  chunks.
- A literal is asked by at most 64 of its trigrams, spread evenly (`MAX_LITERAL_TRIGRAMS`). A literal of more
  trigrams narrows a little less and loses nothing.
- A run of word characters longer than a chunk is cut between two code points, and its pieces are words of their
  chunks: a piece within the word limit is indexed though the text has no such word. A word within the limit is
  never cut.
- A text of a script without spaces (Chinese, Japanese, Thai) is one word from punctuation to punctuation; the
  literal leg is the one that finds a term inside it.
- Deleted entries of the FTS5 tables are removed by FTS5's own merges; nothing here compacts the database.
- Nothing here asserts a time. On 35 million characters of this repository's sources, `put` took about ten seconds
  in memory.

## Tests

The flake check `ponygirls-pi-search` type-checks the sources and the tests and runs `node --test tests/*.test.ts`
(Node 24.22 or later) under the repository's JUnit gate, which rejects a failure, an error, a skip and a run without
a test. A bare `node --test` does not reject a skip. The contract cases run against an index in memory and one in a
directory.
