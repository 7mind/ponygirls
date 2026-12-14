# @ponygirls/pi-search

The local search engine of the Pi extensions (`docs/drafts/20261205-1815-local-search-engine.md`, section 6). Its
text half is a SQLite index (`node:sqlite`, FTS5) that names the documents that can contain a literal and ranks
chunks by words. It stores no text, and it is as private as the text it indexes. It also stores the embedding
vectors of chunks and ranks them exactly (below, Vectors), answers "the chunks nearest to this vector" from a
USearch graph over them, which a process builds in memory or, where one process writes it to a file, maps from that
file (below, The graph, and A graph as a file), and has the client of an embedding service (below, the embedding
client). One object puts these together (below, Semantic and hybrid search): it
embeds the chunks in the background and answers a query in words by meaning, alone or joined with the word
ranking. Everything but the graph depends on Node's own modules only; the USearch addon is loaded when a graph is
opened, or a semantic search with a service. The tools that use the engine are not here.

```ts
import { openSearchIndex } from '@ponygirls/pi-search';

const index = openSearchIndex({ directory: '/path/to/session.jsonl.search' });   // directory: null: in memory
index.put({ key: 'entry-17', digest: sha256OfText, text });
index.literalCandidates('Drawer 123', { kind: 'all' });             // { kind: 'narrowed', keys } or { kind: 'unnarrowed' }
index.words('HTTPServer restart', { kind: 'keys', keys }, { limit: 10, offset: 0 });   // { hits, total }: every word
index.wordKeys('HTTPServer restart', { kind: 'all' });              // the keys that all pages of words name
index.anyWords('why does the server restart', { kind: 'all' }, { limit: 10, offset: 0 });   // any of the words
index.digests();                                                    // key to digest, of every document
index.read(() => [index.counts(), index.digestOf('entry-17')]);     // several reads of one state, no write lock
index.close();
```

## The contract as built

**Documents.** `put` indexes `text` under `key`. The same key with the digest held does nothing, whatever the text
is; another digest replaces the document's entries. The engine never computes a digest. `digestOf`, `remove` (whether
a document was removed) and `counts` (documents and chunks) read and change the same store. `digests()` is the
digest under every key the index holds, as a map: what `digestOf` says of each, read in one statement. Its cost is
one row a document, so a consumer that wants the digests of most of its documents asks it once and not `digestOf`
for each. A text is any JavaScript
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

**`wordKeys(query, scope)`** is the set of the keys of the documents in scope of which some chunk matches as
`words` says: the keys that the pages of `words(query, scope, …)` name, all pages together, each once. It ranks
nothing and reads them in one statement, so its cost is one row a matching chunk, and under a scope of keys also
the reading of that scope. It is for a consumer that wants every document holding the words and orders them itself; reading
the pages of `words` to the end costs a count and a sorted statement over all matches for every hundred of them.
It refuses a query as `words` does (`query-too-long`, `no-word`, `word-too-long`); no match is the empty set.

**`anyWords(query, scope, page)`** ranks the chunks in scope that hold at least one of the words the query asks
for. No search of this package uses it: it was the word leg of `hybrid` for a few hours and was taken out of it
after a measurement (below, Semantic and hybrid search); it stays for a consumer that wants this ranking and for
the experiment that measured it. What a query asks for is what `words` reads in it: of each longest run of word
characters its words, and its parts where they are other words; each asked word is one term, however often the
query has it. The FTS5 expression
is those terms joined by `OR` (`restart HTTPServer now` asks for `restart`, `httpserver`, `http`, `server`, `now`).
The order is that of `words`: BM25 as FTS5 computes it for the expression, higher first, then the key, then the
start. So a chunk with more of the asked words, and with rarer ones, stands before a chunk with fewer or more
common ones, and a chunk that holds every word of a lookup leads; BM25 is the only treatment of frequent words
(no list of stop words, no stemming, no weights). A query and the bounds of a page are refused as `words` refuses
them, with the same reasons. `total` is this search's own, the chunks in scope that hold any asked word, and an
offset is beyond it or not by the rule of `words`; so a page that `words` refuses as beyond its total may be
answered here. A query whose words no chunk holds is answered with an empty page. A query of one run that is one
word is answered as `words` answers it.

**Scope** restricts these searches, inside SQLite, to the documents whose keys it lists (`keys`) or to the
documents of the groups it names (`groups`, below). An `unnarrowed` answer stays `unnarrowed` under a scope of keys,
and under groups that have a document.

**Groups.** A document can name one group: `put({ key, digest, text, group })`, a string within the bounds of a key
(`name-not-storable` otherwise). A `put` without `group` says the document belongs to none. A `put` of a key with
the digest held and another group, or none, changes the group and nothing else: the text is not read, no chunk is
cut again and no vector is lost; with the same group too it writes nothing. A `put` of another digest replaces the
document in the group that put names.

`literalCandidates`, `words` and `anyWords` take `{ kind: 'groups', groups }`, a set of names. The narrowing is
exact: the answer is the answer of the same call without a scope with the documents of other groups and of no group
left out, in the same order and with the same scores; `total` and a page's `limit` count what is left. The scores
are still those of the whole index. An empty set, and names that no document has, give the empty answer
(`{ hits: [], total: 0 }`, `{ kind: 'narrowed', keys: ∅ }`), also for a literal that the index cannot narrow; an
offset above 0 is then refused as beyond any other total. Where a document belongs to one of the groups, a literal
that the index cannot narrow is `unnarrowed` as under any scope. The filter asks each match for its group and reads
no list of keys, so a search narrowed to groups does the work of the same search without a scope and returns less.
For a literal that is the whole of it: the candidates are found first, in the whole index, and then each is asked
for its group, so the scope saves nothing of the search and costs little. A word search under groups saves the
scoring and the sorting of the matches outside them. What a scope of groups adds is the set of the names given,
which each statement of a call reads once (two for a word search), so that part grows with the names (Limits,
below).

`removeGroup(group)` removes documents of the group with their chunks and vectors, as `remove` does for one. One
call removes whole documents, in the order they were put, until those removed had 32 chunks together
(`REMOVE_GROUP_CHUNKS`; a document without a chunk counts as one) or none is left, in one write transaction, and
returns `{ removed, more }`: how many documents it removed, and whether documents of the group are left. `more`:
call again. Another connection reads the state before a call or after it, and a call that fails removes nothing.
The bound is there for the write lock (Limits). A name that is no group's removes nothing. Inside `transaction`
the call is part of the caller's transaction, bound and all.

The vectors, the graph and the search by meaning take a scope of groups too, with the same meaning: the chunks of
the documents of the groups named, and nothing for an empty set or for names that no document has. `Vectors.counts`
and `Vectors.exact` find the vectors of groups from the groups, so their cost is that of the groups' chunks and not
of the index; what the graph does with such a scope is said under The graph, and what `semantic` and `hybrid` do
under Semantic and hybrid search.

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
with SQLite's error. On a simultaneous first open SQLite can return `SQLITE_BUSY` immediately while switching to
WAL. The index, session catalogue and Historian journal retry only that switch within the same five-second budget,
not the caller's transaction.

**`read(body)`** runs `body` in one read transaction: the reading members it calls (`digestOf`, `digests`,
`counts`, `literalCandidates`, `words`, `wordKeys`, `anyWords`, and the synchronous reading calls of the vectors
and the graph) read one state of the index, the one of the first read. It takes no write lock, which `transaction` does. **The
transaction ends when `body` returns, so `body` is synchronous.** A body that returns a promise is not accepted by
the type (`Synchronous<T>`), and is refused when it is run (`ReadBodyNotSynchronous`): what is refused then is
what the language awaits, an object or a function with a callable `then`, also where the type does not know it
for a promise. What such a body does after its first `await` is outside the read. The asynchronous calls of the semantic search (`step`, `semantic`, `hybrid`) take no part in a `read`: each
reads its own state when its request has come back. What the
journal mode gives: an index in a directory is in WAL mode, where a reader waits for no reader and no writer, and
a writer for no reader; another connection may write and commit while `body` runs, and `body` goes on reading the
state it began with. A read that is held open keeps SQLite from moving the write-ahead log past its state into
the database file, so the log grows until the read ends. An index in memory has one connection. **A call that
writes inside `read`** is refused with `WriteInsideRead` and writes nothing: a read transaction is not turned
into a writing one. `put`, `remove`, `transaction`, a vector put (`Vectors.put`) and a space dropped
(`dropVectorSpace`) are refused before they look at what they were given, also a call that would have written
nothing or would have been refused for what it was given. **Nesting** is the
store's for every transaction: a `read` or a `transaction` inside an open one runs in it and begins none. So
`read` inside `read` reads the outer state; `read` inside `transaction` reads what the transaction wrote and
refuses a write until its body ends; `transaction` inside `read` is refused.

**Versions.** The index records two sets of versions. Its text half records the version of its format, of the word
rule and of the chunk rule: opening an index of other ones empties the text half, and the consumer puts its documents
again. Its vectors record the version of their stored form and of the chunk rule: opening an index of other ones
removes every vector and every space, and with them the record of a saved graph (A graph as a file). So a change of
the format or of the word rule empties the text and keeps the vectors, and a change of the chunk rule empties both. An
index made before the store had vectors gains their tables when it is opened and loses nothing. A connection whose
index was emptied, in either half, by a process of other versions fails each call with `IndexVersionChanged`. A
database without a version record is not touched: opening it fails.

**An index made before a document could name a group** (the engine up to commit `3ff457ff8`) gains the groups when
it is opened and loses nothing: its table of documents gets one column, a table of group names and an index over
the documents that have a group are added, no version changes, and every document of it has no group. That first
opening, unlike every later one, takes the write lock: it waits up to five seconds for another connection's write
transaction, fails with SQLite's error if that does not end, and reads the table of documents once to make the
index. A process of
that earlier engine goes on working on an index that this one has opened, beside it or after it: it reads every
document, grouped or not, and answers as this engine answers without a scope. What it writes it writes as it always
did, so a document that it puts, or replaces with another text, has no group afterwards, also where the document
replaced had one; a document it leaves alone, or puts again with the digest held, keeps its group.

## Vectors

```ts
import { openVectors } from '@ponygirls/pi-search';

const vectors = openVectors(index, { id: spaceId, dimensions: 768 });
const chunks = vectors.missing(64);                       // chunks of the index without a vector in this space
vectors.put(chunks.map((chunk, at) => ({ chunk, vector: embedded[at] })));
vectors.exact(queryVector, 10, { kind: 'all' });          // [{ chunk: { key, digest, start, length }, score }, ...]
```

**What a vector belongs to.** A vector is stored for a space, a document's key and digest, and a chunk's start and
length. It is live while the index has a document of that key with that digest and a chunk of that start and
length. Only live vectors are counted, ranked, read or reported. A chunk is named everywhere with its digest
(`ChunkRef`: key, digest, start, length): `missing` gives the digest of the text to embed, and `put` stores a vector
only while the index still holds that text under the key. A document replaced while its text was being embedded
refuses the vector, also where the new text has a chunk at the same start and length.

**When a document goes, its vectors go.** `put` of a document deletes, in its transaction, the vectors stored under
that key for another digest, in every space; `remove` deletes those of the key. Both do so whether or not the index
holds the document, because the vectors outlive the text half (above). The same key and digest put again after the
text half was emptied makes that document's vectors live again, with their values and under new ids (below): they
are not `missing`. Vectors of a key that is never put or removed again stay in the database, unserved.

**The stored form.** A vector is brought to unit length (the norm is the square root of the sum of the squares,
added in the order of the components in double precision; each quotient is rounded to a 4-byte float) and each
component is stored as the nearest 2-byte float, little-endian. `read` and `exact` work from the stored components,
so a vector read back is the stored one, not the one given, and its length is 1 only to the precision of 2-byte
floats. A platform that is not little-endian is refused.

**Ids.** Ids ascend over all spaces of an index, and the id of a committed vector is never given to another
vector, also when the vectors are removed for other versions: the highest id given is carried over. A second vector
for a chunk deletes the first and gets a new id. **An id is live once**: a vector that stopped being live never is
live again under its id. A document replaced or removed deletes its vectors; and where vectors were kept for a text
that the index did not hold (the text half emptied for other versions), `put` of that document gives them new ids
in its transaction, above every id given before, in the order they had, their values unchanged. So whoever has
read the vectors up to an id finds every vector that is live later above it. What a transaction sees of its own
writes, ids included, is undone with it when it is taken back, so a caller that keeps an id, such as the graph
over the vectors, reads it from committed state.

**`put(vectors)`** stores one vector for each chunk named, all or none, also inside a transaction of the caller's
that goes on after a refusal. A `VectorRefusal` with its `reason` is thrown, and nothing stored, for: more than
1,024 vectors (`too-many-vectors`, `MAX_VECTOR_BATCH`); a vector of another length than the space's dimensions
(`wrong-dimensions`); a component that is not finite (`not-finite`); nothing but zeros (`zero-vector`); a chunk that
is not, by key, digest, start and length, a chunk of the index now (`not-a-chunk`).

**`missing(limit)`** is the first `limit` chunks of the index without a live vector in the space, by key (by code
point), then start. **`counts(scope)`** is the chunks in scope and how many of them have one. `limit` is 1 to 1,024.
`counts` looks up a document and a chunk for every chunk in scope: about 0.7 s for 339,000 chunks that all have a
vector of 768 dimensions, 0.5 s for vectors of 128, 0.28 s under groups that hold 100,000 of them, 3 ms under a
group of 1,000 (A graph as a file, What a graph as a file costs).

**`exact(query, k, scope)`** brings the query to unit length as it does a stored vector (and refuses what `put`
would refuse), and gives every live vector in scope a score: the products of the query's components and the stored
ones, added in the order of the components in double precision. It returns the `k` best, higher score first, equal
scores by key (by code point), then start. `k` is 1 to 100 (`k-out-of-range`). It reads the vectors in pages of
1,024 by ascending id inside one read transaction, and keeps only the best `k` between pages; under a scope of
groups it reads the vectors of the groups' documents, a row at a time, and no other.

**`exactAfter(query, k, scope, afterId, limit)`** is `exact` over no more than the first `limit` live vectors in
scope with an id above `afterId`, ids ascending. It returns the `k` best of them (`hits`), how many it weighed
(`ranked`) and the id of the last of those (`lastId`; `afterId` where there was none). It is how a reader of a saved
graph ranks what is newer than the graph. `limit` is a whole number from 1.

**`read(afterId, limit)`** returns up to `limit` (1 to 1,024) live stored vectors of the space with an id above
`afterId`, ids ascending, each with its chunk. **`live(ids)`** returns those of `ids` that are the id of a live
vector of the space; anything else in `ids` is left out. **`stored(ids)`** returns the live stored vectors whose
id is among `ids` (at most 1,024 different ones), ids ascending, each with its chunk.

**Spaces.** A space is named by its id (a string under the bounds of a key) and has one number of dimensions. It is
held from its first `put` until it is dropped. `openVectors` writes nothing; it refuses a space that the index holds
with another number of dimensions (`space-of-other-dimensions`), and so does every later call. Spaces do not see
each other's vectors or ids. `vectorSpaces(index)` lists the held spaces by id with the number of their live
vectors; `dropVectorSpace(index, id)` deletes a space with its vectors, after which the id can be held with another
number of dimensions. An id that no space is held under, or that no space can have, deletes nothing.

**Scope, transactions and connections** are those of the store: a scope is filtered inside SQLite, every call is
one transaction or part of the caller's, and what one connection commits another reads. A scope is everything, a
set of keys or a set of groups.

**Limits.** `exact` is a measuring instrument: 20,000 vectors of 768 dimensions took 0.15 to 0.2 s in memory, and
339,000 took 3 s. It visits the vectors of every space of the index to find those of one, and those of every key to
find those of a scope of keys. `missing` reads the chunks from the first key on at each call (40 ms for 20,000 chunks
that all have vectors). No table of a text half of a later format may have a name that begins with `vector`: emptying
the text half drops every table whose name does not.

## The graph

```ts
import { openVectorGraph } from '@ponygirls/pi-search';

const graph = openVectorGraph(index, vectors, { clock: performance });
while (graph.advance({ vectors: 2_000, milliseconds: 500 }) > 0) await nextTurn();   // builds in slices
graph.nearest(queryVector, 10, { kind: 'all' });                // { hits, lacking, method: 'graph' }
graph.close();
```

**What it is.** A USearch graph (HNSW) over the stored vectors of one space. **The graph of `openVectorGraph` lives in
memory only and is built from the table at each start**: `openVectorGraph` gives an empty graph, `advance` builds it
from `Vectors.read`, and nothing of it is written to disk, for an index in a directory as for one in memory. No table
is made for it and no file: a consumer that never asks for a file sees none. A graph that one process writes to a file
and others map is opened by other calls (A graph as a file, below); what this section says of `nearest`, of `advance`
and of keys that are not live holds for it too, with the differences said there. Until a graph is built, `lacking`
says how much it does not hold yet (below). Its keys are vector ids. `vectors` must be the vectors of `index`.
`openVectorGraph`, `nearest` and `advance` refuse a space that the index holds with other dimensions, as the vectors
refuse it (`space-of-other-dimensions`). The settings are those of the measurement in the proposal's section 4.3 and
are not options: inner product over the stored unit vectors, 2-byte floats, connectivity 32 (`GRAPH_CONNECTIVITY`),
256 candidates at insertion (`GRAPH_EXPANSION_ADD`), search effort 1,024 (`GRAPH_EXPANSION_SEARCH`). Insertion and
search run on one thread: with more, the addon leaves inserted vectors unreachable
(`docs/drafts/20261205-1815-local-search-engine/usearch-addon-facts.md`).

**The addon** is the flake package `usearch-node`, linked as `node_modules/usearch` of the built package. It is
loaded by `openVectorGraph` and by nothing else, so the rest of the package works where it cannot load; there,
`openVectorGraph` throws `VectorGraphUnavailable` with the loader's error as its cause. Besides the store and the
addon a graph touches one thing, which is passed to it: a clock (`now()` in milliseconds; only differences are
used).

**`nearest(query, k, scope)`** gives the `k` chunks in scope nearest to the query. The query is checked and brought
to unit length, and `k` bounded (1 to 100), as `Vectors.exact` does it, with the same refusals. Every key the graph
returns is looked up in the table before it is handed out, so a hit is a chunk of the index now, in scope, and its
score is that of its own stored vector as `exact` computes it; the order is that of `exact`. What the graph itself
ranked by, distances over 2-byte floats, is not handed out. The answer is approximate in one way only: a chunk that
belongs among the `k` nearest may be missing from it (`agreement` measures how often).

- **Scope `all`** is always answered by the graph: `method: 'graph'`.
- **A scope of keys or of groups** with at most 1,024 live vectors (`SMALL_SCOPE_VECTORS`) is ranked by
  `Vectors.exact`: `method: 'exact'`, and nothing is lacking. A larger one is answered by the graph, which cannot
  filter: it is asked for 1,024 keys, what is outside the scope is dropped, and while fewer than `k` are left and
  the graph has more, it is asked for four times as many. The last question asks for every key the graph holds. A
  key is in a scope of groups when the document of its vector belongs to one of the groups now.
- **`lacking`** is the number of live vectors in scope that the graph does not hold: those with an id above the
  last one it took in, counted in the store at each call without reading a vector. It is how a caller sees a graph
  that is not built yet: an empty graph answers no hits and counts every vector in scope. `nearest` adds nothing to
  the graph.

**`advance(budget)`** is the only thing that grows the graph. It adds the stored vectors after the last id the
graph took in, in the order of their ids, 64 read at a time (`ADVANCE_PAGE_VECTORS`), and stops after
`budget.vectors` insertions or when `budget.milliseconds` have passed on the clock given to `openVectorGraph`,
which it reads once when it begins and once before each insertion. It returns how many live vectors of the space
the graph still lacks. A budget that is not a whole number of vectors from 1 and a time above 0 is refused.

**Why the last id is enough.** An id is live once (Vectors, above): a vector that stopped being live never is live
again under its id. So every live vector that the graph does not hold has an id above the last one it took in, and
the graph keeps no list of ids to come back to.

**Keys of vectors that are not live.** A document replaced or removed deletes its vector rows; their keys stay in
the graph until `nearest` meets them, drops them from the answer and takes them out of the graph. They cost room
in the graph's answers, not correctness. Each `advance` counts them: the keys the graph holds, less the live vectors
of the space with an id up to the last one taken in. When that is more than a quarter of the keys
(`STALE_KEYS_SHARE`), `advance` discards the graph and builds it again from the first id; until it is built,
`nearest` answers from what is there and `lacking` counts the rest.

**`agreement(queries, k)`** is the share of the `k` nearest by `Vectors.exact`, over all the queries and scope
`all`, that `nearest` returns; 1 where `exact` returns nothing. It measures the graph as it is, a graph that lacks
vectors included.

**Several graphs** on one index, in one process or in several, each are built from the same table. A vector put
through one connection is added by the `advance` of another's graph, and a document removed through one is not
answered by another's, because every answer is checked against the table. A space dropped, or versions that
remove the vectors, leave a graph that answers nothing and lacks nothing until vectors are put.

**Transactions.** A graph is not transactional. `openVectorGraph` and `advance` read committed state and are
refused inside a transaction of the index (`VectorGraphRefusal`, `in-transaction`). `nearest` inside one answers
from the graph as it is, checked against what the transaction sees: a document it removed is not answered, a vector
it put is counted in `lacking`; the graph itself is not changed there, since the transaction may be taken back.

**What it costs**, measured for 20,000 vectors of 768 dimensions in clusters, on a busy host, one run each:

- **Building, at each start.** An insertion took 0.6 to 1 ms (2 ms was measured for vectors without clusters):
  12 s for the 20,000 in slices of 500 ms. By these figures, not measured: one to four minutes of slices for
  100,000 vectors, the largest session.
- **Each `advance` counts in the store**, whatever its budget: the live vectors up to the last id taken in, and
  those after it. That was 40 ms for 20,000 vectors when there was nothing to add, and grows with their number.
  A budget not much longer than the count spends its time counting: in slices of 50 ms the same graph took 37 s
  to build.
- **`nearest`**: 2.3 ms under scope `all`, 18 ms under a scope of 5,000 keys, 41 ms for a small scope ranked
  exactly. On a graph that is far behind, the count for `lacking` reads every live vector after the last one held:
  39 ms on an empty graph.
- A scope is filtered after the graph answered. A scope that holds few of the vectors near the query makes the
  graph answer with all its keys: time that grows with the graph, not with `k`.
- `advance` blocks the process while it runs: a slice is as long as its budget, one insertion and the counts.
- A graph is held whole in memory by every process that opens one, beside the store.
- At the size of 339,000 vectors of 768 dimensions these become: 505 s to build (1.5 ms an insertion under a load
  of 60), 0.7 s for the count of each `advance`, and about 900 MB of memory in each process. That is what A graph
  as a file is for.

## A graph as a file

```ts
import { nodeGraphFiles, openVectorGraphReader, openVectorGraphWriter } from '@ponygirls/pi-search';

// The one process that writes:
const files = nodeGraphFiles();
const writer = openVectorGraphWriter(index, vectors, '/path/to/graph', { clock: performance, files });
// It goes on from what was saved, not from the first vector.
while (writer.advance({ vectors: 2_000, milliseconds: 500 }) > 0) await nextTurn();
writer.save();                                                    // { generation, frontier, vectors, bytes }

// Every other process:
const reader = openVectorGraphReader(index, vectors, '/path/to/graph', { files });
reader.nearest(queryVector, 10, { kind: 'groups', groups });     // { hits, lacking, method }
reader.state();                                                   // { mapped, unmapped, newer, lacking }
```

A graph of 339,000 vectors takes minutes to build, so a consumer of that size builds it in one process and lets
the others map it. The file is derived: the vectors stay in the store, and the file can always be built again
from them.

**One writer, by the caller's word.** `openVectorGraphWriter` gives the graph in memory of the section above,
with two additions: it is read from the saved file where the store names one that can be used (so a writer that
starts again adds only what is newer than the file), and `save()` writes it. The engine does not arbitrate between
writers: the caller guarantees that an index has one at a time (below, Two writers).

**The store and the file.** The directory is the caller's: it is created where there is none, mode 0700, and held
to the privacy of an index's directory (it may be that directory). It is the directory of one index: a writer
removes every file in it that has the name of a saved graph and that its own store does not name, so two indices
never share one. A saved graph is one file, `graph-<generation>-<token>.usearch`, whose token no other save has:
the graph as the addon writes it, and after it the file's own name. The addon reads a graph from the start of a
file and leaves what follows alone (2.26.5; every reader of the tests maps such a file), so a file says of itself
which save wrote it. The store names it: the table `vector_graph`
has one row a space (the space's row, which no second space gets) with the version of the saved form
(`GRAPH_FILE_FORMAT`), the generation, the token, the last vector id the graph took in (`frontier`), the number of
its keys and the size of the file. The table is made when the first writer is opened, and has the prefix of the
vectors' tables: when the vectors are removed for other versions, it goes with them.

**`save()`** does, in this order: counts the keys of vectors that are not live (below); writes the graph to a new
file, and the file's name after it; waits until the file is on the disk (`fsync`), then until its name is; writes the
row, in one transaction that first reads it; removes the files of the directory that have the name of a saved graph
and that no row names. So the row is written last, and a file that a row names is never written again. It returns the
saved graph, or null where it wrote nothing: the store holds no vector of the space, or the graph was discarded or is
behind (below). It is refused inside a transaction of the index. It blocks the process while it counts and writes.

**Whatever the writer was doing when it died, a reader finds a whole generation**: the one before where the
writer died before the row was committed (a file half written, written and not on the disk, on the disk and not
named), the new one where it died after (the files of the generation before not removed yet). A writer that is
opened removes the files that no row names. Not tested, because no test can end a process inside SQLite's commit:
that the row is there whole or not at all is SQLite's. After a loss of power the store may have lost its last
commits (it runs with `synchronous = NORMAL`): it then names a generation whose file was removed, a reader maps
nothing and says `missing`, and the writer builds from the first vector.

**Readers map.** `openVectorGraphReader` never builds and never writes, in the store or in the directory: it makes
no table, and no directory. At each call (`nearest`, `state`, `look`) it reads the row of its space and, where
that names another graph than the one mapped, maps the file (`view`: milliseconds, whatever the size). It maps a
file only if it is what the row says; `state().unmapped` says why it is not:

- **`not-saved`**: the store names no graph for this space. None was saved, or the space is another one: a model
  adopted since has another space, and a space dropped and held again is another space.
- **`another-format`**: the row is of another `GRAPH_FILE_FORMAT`.
- **`missing`**: there is no file of that generation and token, or no directory. Files of other generations in the
  directory are not looked at.
- **`cut-short`**: the file is shorter than the row says.
- **`another-graph`**: the file is longer than the row says, does not end in the name that the row gives it, is
  no graph of the addon, or has other dimensions, another connectivity or another number of keys than the row and
  the space say.

So a whole file that another save wrote, for another space or as another generation, is refused under the name
that the row gives, also where it has the same size and as many keys: it ends in its own name. A writer resumes
from a file under the same conditions. What is not found out: a file put together by hand from the graph of one
save and the name of another, and bytes changed inside a file. No digest of a file is taken: it would read the
whole file at every mapping (SHA-256 made 1.4 GB a second on this host: 0.4 s for 586 MB).

**A mapped graph goes on answering.** A file that was mapped stays a whole graph of the space whatever the store
names later, and every answer is checked against the table, so a reader answers from the graph it has mapped until
it has mapped another: while the next generation is written, after the file was removed, and where the graph named
now cannot be mapped (`state()` then says both: `mapped`, and why the named one is `unmapped`). It maps the new
generation at its first call after the store names it. Where the store names no graph, none is mapped. Inside a
transaction of the caller's, a reader sees the row as the transaction does; a file that this state names may be
removed already, so a caller that reads in a transaction calls `look()` before it begins, as the semantic reader
does. Outside one, a reader that finds the named file gone, before the addon maps it or while it does, reads the
row again, up to three times (`MAP_ATTEMPTS`): a writer that removed the file has named the next.

**`nearest` of a reader** answers from three sources, each hit a chunk of the index now, in scope, with the score
of its own stored vector, in the order of `exact`:

- **A scope of few live vectors** (keys or groups, at most 1,024) is ranked exactly as a whole, as by any graph.
- **The mapped graph**, asked as the graph in memory is asked. A reader cannot take the keys of vectors that are
  not live out of a mapped graph: it drops them from the answer and asks for more.
- **The tail**: the live vectors in scope with an id above the graph's `frontier` are ranked exactly, the first
  4,096 of them by id (`TAIL_EXACT_VECTORS`). An id is live once, so every live vector that the graph does not
  hold is among them. `lacking` is the number of live vectors in scope beyond those 4,096: what the answer was
  made without. Where no graph is mapped, the tail begins at the first vector.

`state()` says the saved graph that is mapped (`generation`, `frontier`, `vectors`: its keys, `bytes`), why the
one named is not mapped, how many live vectors of the space are `newer` than the mapped graph, and how many of
those an answer under scope `all` is `lacking`.

**Keys that are not live, and building again.** A writer's `advance` does not count them, as the `advance` of a graph
in memory does at every call: the count reads every vector up to the last one taken in (0.7 s for 339,000). `save()`
counts instead. Where more than a quarter of the keys are of vectors that are not live (`STALE_KEYS_SHARE`), it
discards the graph and writes nothing; `advance` then builds it again from the first id. While the graph that is built
again does not hold yet what the saved one holds (`state().behind`: it has neither taken in every live vector nor come
to the last id of the saved one), `save()` writes nothing, so readers keep the whole graph, dead keys and all, until
the new one holds as much. The graph built again may end below the saved one's last id, where the vectors of the
highest ids are gone: it is saved when it lacks nothing. So removals alone change no file: a file keeps its dead keys
until its writer saves again, and a writer saves by itself only after new vectors (Semantic and hybrid search, One
writer and many readers). A writer that is ended while it builds again loses that work: the next one resumes from the
saved file, and its next save counts and discards again, so the file loses its dead keys only when one writer lives
through a whole building. What a reader pays for them meanwhile is asking the graph for more keys; it never answers a
chunk that is not live. **A save that fails** after it began its file (a full disk, `another-writer` at the row)
leaves that file in the directory, named by no row. The next save that succeeds and the next opening of a writer
remove it; until then it takes the room that the next attempt needs.

**`nearestWithNewer` of a writer** answers as `nearest` of a reader does, from the graph in memory in the place
of the mapped one: the graph, and the first 4,096 live vectors in scope that it has not taken in, ranked exactly;
`lacking` is the live vectors in scope beyond those. `nearest` and `nearestHeld` of a writer are those of every
graph.

**`state()` of a writer** says the saved graph that the store names as this writer saved it or found it
(`saved`), why it did not resume from the one it found (`notResumed`: one of the reasons of the table but
`not-saved`), how many vectors the graph took in since it was saved or resumed (`unsaved`), and whether it is
`behind`.

**Two writers** are the caller's fault, and are found out where that is cheap. Each `save` and each `advance`
first reads the row: where it names another graph than the one this writer saved or resumed last, another writer
has saved, and the call throws `VectorGraphRefusal` (`another-writer`) and changes nothing in the store. No
writer writes a file that a row names, so a mapped file is never changed under a reader. What is not found out:
two writers of which neither has saved yet both build; and a writer that is opened removes a file that another
has written and not named yet, after which the store names a file that is gone, readers say `missing` and rank
the tail only, until the next save.

**An index that the landed engine wrote** opens as before and is not changed by being opened, by a graph in memory or
by a reader. The first opening of a writer adds the table `vector_graph` in one write transaction (it waits up to five
seconds for another writer of the store) and changes nothing else. An engine that does not know the table works on
such an index as before, beside this one or after it (tested with the package of `3ff457ff8`, the one the check
builds; not with the package of this unit's base, whose vector tables are the same): it puts and removes documents and
vectors, which readers then find newer than the file or not live; where it drops a space, the row of that space is
left behind, names nothing that a reader looks at, and is removed, with its file, by the next save of a writer.

**What a graph as a file costs.** Measured by `scripts/experiments/local-search/graph-file-trial.mjs` on 339,000
synthetic vectors in 512 clusters, documents of one chunk in groups of 1,000, the index and the file in memory-backed
storage, on a host of 128 hardware threads under a load of 50 to 70 (137 when the runs began), at a lowered priority,
one run each; medians of 40 questions for 10 chunks unless said. Read them as orders of magnitude.

| What | 768 dimensions | 128 dimensions |
|---|---:|---:|
| The store with the documents (a few words each) and the vectors | 738 MB | 169 MB |
| Building the graph from the first vector | 432 s, 1.28 ms a vector | 180 s, 0.53 ms a vector |
| The writer's resident memory after building | 972 MB | 541 MB |
| The file | 586 MB | 172 MB |
| A save: the count of the dead keys, the file, its sync, the row | 1.10 s | 0.87 s |
| One `advance` of a writer with nothing to add | 0.2 ms | 0.1 ms |
| A writer that starts again: reading the file | 0.64 s | 0.24 s |
| Its resident memory then | 707 MB | 293 MB |
| Taking in 4,000 newer vectors, and the save after | 5.3 s, 1.15 s | 2.9 s, 0.67 s |
| A reader: opening the index, mapping the file, `state()` | 88 ms | 85 ms |
| Its resident memory then (its own, not the file's pages) | 206 MB (59 MB) | 201 MB (54 MB) |
| Its first `nearest` | 18 ms | 13 ms |
| `nearest`, scope `all` | 6.1 ms | 3.7 ms |
| `nearest`, one group of 1,000 vectors (ranked exactly) | 12.6 ms | 8.5 ms |
| `nearest`, 10 groups, 10,000 vectors | 22.9 ms | 15.5 ms |
| `nearest`, 100 groups, 100,000 vectors | 13.5 ms | 8.5 ms |
| `nearest` of 100 chunks: scope `all`; 100 groups; 10 groups | 8.5; 18.4; 121 ms | 4.4; 13.8; 96 ms |
| `nearest`, scope `all`, 1,000 vectors newer than the file | 22.6 ms | 10.3 ms |
| `nearest`, scope `all`, 4,000 vectors newer than the file | 42.3 ms | 21.5 ms |
| A reader's resident memory after 41 questions (its own) | 704 MB (62 MB) | 286 MB (56 MB) |
| Two readers of one file at once, each: resident; proportional | 704 MB; 356 MB | 286 MB; 143 MB |
| `Vectors.counts`: scope `all`; 100 groups; 10 groups; 1 group | 658; 256; 26; 2.8 ms | 476; 199; 21; 2.3 ms |
| `Vectors.exact` of 10: scope `all`; 100 groups | 2.98 s; 0.96 s | 1.92 s; 0.62 s |
| Of the 10 nearest by `exact`, returned: scope `all`; 100 groups | 200 of 200; 200 of 200 | 200 of 200; 200 of 200 |

- **Agreement** is of 20 questions, on vectors in clusters; it says that a reader answers what the graph in memory
  answers at this size, and nothing of real embeddings.
- **A reader's memory is mostly the file's.** The pages of a mapped file are shared by its readers and belong to
  the system's cache: what a reader adds of its own was 54 to 62 MB after scope `all`, and 127 and 156 MB after
  questions with 1,000 and 4,000 newer vectors of 768 dimensions. A writer holds the whole graph as its own.
- **A scope that holds few of the vectors near the query is the dear case**, as for every graph here: 10 groups
  hold 3 % of the vectors, so 100 chunks of them are found only among the nearest 4,096 keys, each of which is
  looked up in the store (121 ms). A scope of at most 1,024 vectors is ranked exactly and does not pay this.
- **These figures were measured before a file ended in its own name**: a file is some 50 bytes longer now, and a
  mapping reads those bytes once.
- **The save's count** is most of a save: 0.35 s was measured for a save of the 768-dimension graph before a save
  counted, and 0.7 s for the count alone (as the `advance` of a graph in memory makes it). A save writes the whole
  file, here into memory; on a disk it writes 586 MB and waits for them.
- **Other runs** of the same trial gave 505 s for the build at 768 dimensions (1.49 ms a vector), and 724 and
  733 ms for `Vectors.counts` under scope `all`.
- **Without a mapped graph** a reader ranks the first 4,096 vectors exactly and counts the rest, which reads every
  vector row once: not measured here; `Vectors.counts` under scope `all` is its order.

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
- `anyWords` scores every chunk that holds an asked word, and a question holds words that most chunks hold. On
  5,004 chunks of this repository's sources a question of ten words took 12 ms (3,492 chunks matched), and the
  dearest query of the bound that was found, the 156 most frequent words that fit 1,024 units, 0.22 s (every chunk
  but four matched); on 20,028 chunks 52 ms and 1.1 s. The time grows with the chunks that match times the terms
  asked; `words` answered the same queries in 1 to 26 ms, since no chunk holds all their words.
- A literal is asked by at most 64 of its trigrams, spread evenly (`MAX_LITERAL_TRIGRAMS`). A literal of more
  trigrams narrows a little less and loses nothing.
- A run of word characters longer than a chunk is cut between two code points, and its pieces are words of their
  chunks: a piece within the word limit is indexed though the text has no such word. A word within the limit is
  never cut.
- A text of a script without spaces (Chinese, Japanese, Thai) is one word from punctuation to punctuation; the
  literal leg is the one that finds a term inside it.
- Deleted entries of the FTS5 tables are removed by FTS5's own merges; nothing here compacts the database.
- **A search narrowed to groups costs what it costs without a scope.** Measured three times on an index of
  2,048 MB of session text (1.02 million documents in 2,156 groups, 1.77 million chunks; in memory-backed storage,
  on a busy host, the three runs at once; medians of 30 queries asked six times, the three runs in turn). Narrowed
  to the 10 groups of the largest project (342,000 documents), with queries of the whole index: `words` 48, 50 and
  16 ms where it took 52, 52 and 22 ms without a scope, `literalCandidates` 33, 31 and 31 ms where it took 33, 33
  and 31 ms; the same project as a scope of its 342,000 keys took 600 to 630 ms and 350 to 370 ms. Narrowed to one
  group of 175 documents: `words` 32, 31 and 8 ms against 51, 50 and 21 ms, `literalCandidates` 30, 30 and 37 ms
  against 33, 33 and 38 ms. A narrowed search is not faster than its matches allow: a pair of very frequent words
  took 1.2 to 1.3 s narrowed to that one group and 1.9 to 2.0 s without a scope; a literal that 630,000 documents
  hold, narrowed to that group, took 0.4 to 0.5 s to pass over all but 125 of them (1.0 to 1.4 s without a scope,
  which returns them all). Narrowed to all 2,156 groups, which leave no document out, `words` took 7 to 12 ms more
  than without a scope and `literalCandidates` 1 to 4 ms more: the names, and one lookup a match
  (`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-census-results.md`, "The index by group").
- **How long `removeGroup` holds the write lock.** One call removes whole documents until those removed had 32
  chunks together: at most 31 chunks and then all the chunks of one more document, however many that document has.
  What takes the time is FTS5, which merges its segments while it commits deletions, in bursts. Measured on the same
  index (in memory-backed storage, on a busy host; not on a disk) for a group of 111,000 documents with 171,000
  chunks, three times: 5,101 calls and about 357 s together; a call took 1.2 ms at the median, 108 ms at the 90th
  percentile and 1.1 s at the 99th, the longest 1.4 s; none took the 5 s that another writer waits. In earlier
  runs with 64 chunks a call the longest was 2.7 s, with 256 it was 7.7 s. A transaction of 256 `put`s on that
  index held the lock for 133 ms at the median and 0.9 s at the longest. A document of very many chunks holds the
  lock for as long as its `remove` would.
  Each call is its own transaction, so the lock is free between two calls, but SQLite keeps no queue for it: a
  caller that calls again at once leaves another connection's writer a gap of microseconds, and that writer, which
  looks for the lock every few milliseconds, can miss every gap and fail after its 5 s. A caller that removes a
  large group beside other writers waits between its calls.
- A group is kept by name while a document names it. A name that no document has any more (its last document was
  removed, replaced or given another group) may stay in the table of names until `removeGroup` of that name;
  nothing can be seen of it.
- Nothing here asserts a time. On 35 million characters of this repository's sources, `put` took about ten seconds
  in memory.

## Tests

The flake check `ponygirls-pi-search` type-checks the sources and the tests and runs `node --test tests/*.test.ts`
(Node 24.22 or later) under the repository's JUnit gate, which rejects a failure, an error, a skip and a run without
a test. A bare `node --test` does not reject a skip. The contract cases run against an index in memory and one in a
directory. `tests/any-words.test.ts` holds the ranking by any word to the word rule alone and its refusals to those
of `words`; `tests/read.test.ts` runs three connections to one index in a directory, one of them inside `read`. The exact ranking is held to a plain loop in the tests over vectors whose stored form the tests work
out themselves. The tests of the graph run the real addon, which the check links as `node_modules/usearch`, over
seeded vectors in clusters; they hold every hit to the scores of `Vectors.exact`, and the graph's agreement with the
exact ranking to a bound (0.97; observed 0.99867 over 300 queries on 6,000 vectors of 64 dimensions). One test
runs a copy of the sources from which the addon cannot be resolved.

`tests/groups.test.ts` holds every search narrowed to groups to the same search without a scope with the other
documents left out, on every page; the vectors and the graph under groups to a plain loop over the vectors of the
groups' documents; and `semantic` and `hybrid` under groups to the same search under the keys of those documents.
`tests/landed.test.ts` runs the package as it was before a document could name a group beside the present sources, on
one index, through that package's entry point. The flake builds it from `tests/landed-3ff457ff8/`, which holds what
the package was built from at that commit, copied byte for byte (`package.json`, `package.nix`, `tsconfig.build.json`,
`src/`), and gives the check its path (`PI_SEARCH_LANDED`); without it the test fails. Nothing of the copy is edited.
This compares it with the commit, from `tests/landed-3ff457ff8/`:

```bash
for f in package.json package.nix tsconfig.build.json $(find src -name '*.ts'); do
  git show 3ff457ff8:nix/pkg/pi-extensions/ponygirls-pi-search/$f | cmp - $f
done
```

The copy and its test may be deleted when an index written by that version can no longer be met: when no host
keeps an index directory that an engine without groups wrote, and none runs such an engine.

`tests/graph-file.test.ts` runs a writer and readers of a saved graph over two and more connections to one index in a
directory. The writer's file system is passed to it, and the tests' one (`tests/graph-file-support.ts`) ends a save at
the step a test names (before the file, with the file half written, written and not on the disk, on the disk and not
named, named with the files before not removed) or lets another process act at that step; after each a new reader and
a new writer are opened. The files that the store names are swapped, cut and emptied on the disk, and whole files of
other saves put in their place. `tests/semantic-file.test.ts` runs the semantic writer and readers with clocks that
the tests move, and holds a reader's pages to the writer's, also before the writer has taken a stored vector into its
graph. `tests/landed.test.ts` also runs the landed package on an index that holds a saved graph. The landed tests of
the graph, of the semantic search and of the landed package are unchanged; in `tests/groups.test.ts` the two cases
that held the refusal of a scope of groups by the vectors, the graph and the search by meaning are replaced by the
cases of that scope.

## The embedding client

`src/embedding/` is the client of an embedding service that speaks the OpenAI embeddings API and says what it serves
in a manifest (`embedding-manifest-v1`). It is a port of the services' contract: `EmbeddingSpace` and
`EmbeddingManifest` of `shared/retrieval-core`, and `EmbeddingService`, `HttpEmbeddingService` and `JsonHttp` of
`shared/model-http`. It stores nothing, retries nothing and decides nothing about adoption.

```ts
import { embeddingService, manifestId, nodeEmbeddingDependencies } from '@ponygirls/pi-search';

const service = embeddingService(configuration, nodeEmbeddingDependencies());   // throws for an invalid configuration
const manifest = await service.current(signal);        // reported: asked now; declared: what the configuration states
const embedder = service.bound(manifest);
const vectors = await embedder.documents(texts, signal);   // Float32Array[], in the order of the texts
const vector = await embedder.query(text, signal);
```

**The space and its id.** `spaceId(space)` is the SHA-256 of the UTF-8 bytes of the compact JSON array
`["embedding-space-v2",model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization]`, as
`EmbeddingSpace.id`; `manifestId` is the id of the manifest's space, and details take no part in it. An unpaired
surrogate is hashed as a question mark, as the JVM hashes it; a space with one is refused wherever a manifest is
validated.

**The manifest.** `parseManifest(text)` gives the valid manifest of a document or throws; `validateManifest` checks
a manifest that code built; `manifestDocument` writes one, members in the format's order. The bounds are the
reference's (`MAX_MANIFEST_BYTES`, `MAX_MANIFEST_NAME_UNITS`, `MAX_MANIFEST_PREFIX_UNITS`, `MAX_DIMENSIONS`,
`MAX_NATIVE_DIMENSIONS`, `MAX_MATRYOSHKA_WIDTHS`); lengths are counted in UTF-16 units. A whole number of a document
is one written in digits only: the reader keeps every number as its document writes it, so `768.0` and `7.68e2` are
refused. Of a member that a document writes twice, the last one is held. A refusal names its fault and holds no
text of the document.

**The configuration** (`EmbeddingConfiguration`) has the members of the block of `nix/lib/embedding-options.nix`:
`operationUrl`, `credentialFile`, `manifestUrl`, the seven members of the space (`model`, `revision`, `dimensions`,
`sendDimensions`, `queryPrefix`, `documentPrefix`, `normalization`), and the bounds `deadlineMs`, `maxBatch`,
`maxInputBytes`, `maxRequestBytes`, `maxResponseBytes`. A member that is not stated is `null`. The identity is
*reported* (`manifestUrl` alone) or *declared* (all seven members, no `manifestUrl`). `embeddingService` checks it
and throws: for both ways (`identity-both`), for neither or a part of the seven (`identity-neither`), for an address
that is no full HTTP URL without user information and fragment, for a manifest URL of another origin than the
operation's (the credential is sent to it), for an empty `credentialFile`, for a bound that is no whole number of at
least 1, a `deadlineMs` above a day or a `maxBatch` above 1024, and for a declared space that is not usable (no
model or revision, dimensions outside 1 to 4000, a normalization other than `cosine`). A declared space that is
usable and outside a manifest's bounds is the `manifest` failure.

**The dependencies** (`EmbeddingDependencies`) are everything the client touches: `fetch` (one HTTP exchange, which
gives the body in the bytes received), the reader of the credential file, and the timer of the deadlines.
`nodeEmbeddingDependencies()` gives those of a Node process; its exchange is made by Node's `http` and `https`
modules on a connection of its own, not by Node's `fetch`, which decodes a compressed body before its bytes can be
counted and refuses the ports that a browser refuses. The client holds no state beside what `embeddingService` was
given.

**The credential** is read from its file before every request, as `BoundedSecretFile` and `JsonHttp.credential` read
it: the path is absolute, its links are resolved, the resolved leaf is a regular file of at most 16,384 bytes of
strict UTF-8; the white space at its end is no part of it (the JVM's white space: a no-break space stays). An empty
credential sends no `Authorization`; any other is sent as `Bearer`. A file that is absent, unreadable, no regular
file, too large or no UTF-8 is the failure `credential` / `unavailable`; a credential with a control character
(below U+0020, or U+007F) is `credential` / `invalid`. No failure, message or thrown value holds the credential or
anything a transport or a file system threw.

**`current`.** Declared: the manifest of the declared space without details, and no request. Reported: a GET of
`manifestUrl` with the credential, within `MANIFEST_DEADLINE_MS` (10 s) and `MAX_MANIFEST_BYTES`; only a status of
200 to 299 is an answer; the answer must be a valid manifest with details.

**`bound(manifest)`** throws the `manifest` failure for a manifest outside its bounds, and under a declared identity
for a manifest of another id than the declared one. Under a reported identity a manifest without details can be
bound (the saved one of an identity that was declared before). A binding is of the manifest as it is when it is
bound: it keeps a copy that nothing can change, and its `manifest` (which has no setter), its prefixes, its
dimensions and its stamp are those of that copy. The manifest that a declared service gives cannot be changed either.

**A request** is a POST of `{"model":…,"input":[…],"encoding_format":"float"}`, with `"dimensions"` after them
exactly when the manifest's `sendDimensions` is true. Each input is the text with the manifest's `documentPrefix`
(`documents`) or `queryPrefix` (`query`) before it. No redirect is followed, and no compression is asked for.

**How `documents` splits.** The texts are put into requests in their order: a request takes the next text for as
long as it has fewer than `maxBatch` texts and its body stays within `maxRequestBytes`. The requests are sent one
after another, each with the whole `deadlineMs` for itself, and the vectors come back in the order of the texts. The
call gives all vectors or fails: when a request fails, the requests after it are not sent and the vectors of the
ones before it are dropped. **A text beyond its bound** fails the whole call with the `input` failure, which names
the index of the text, before anything is sent: a text that with its prefix has more than `maxInputBytes` bytes of
UTF-8 (`input-bound`) or an unpaired surrogate (`not-encodable`), and a text whose request would be beyond
`maxRequestBytes` when it holds that text alone (`request-bound`). Nothing is cut. A call without a text is
refused too (`no-text`). `documentsInOneRequest` checks the texts in the same way and sends the first of those
requests only: it gives the vectors of the texts that request holds.

**An answer** is taken in this order, and nothing of it is touched before the checks before it have passed. A
status that is no answer is `status` (a POST is answered by every status below 400, as in the reference). Under a
reported identity the header `X-Embedding-Space` must then be the bound manifest's id, once: an answer without it
(`stamp` / `absent`), with another value or with two (`stamp` / `other`) is refused before its body is touched.
Under a declared identity no header is examined. The body is read up to `maxResponseBytes` of the bytes received,
whatever its `Content-Encoding`; with the chunk that crosses the bound the failure is `response-bound` and the
request is aborted at once, without waiting for the body to close. A body that is no UTF-8 or no JSON is
`not-json`, a compressed one included: none is decoded. Then `data` must hold as many entries as the request had
texts, each with its `index` (0 to the count less one, each once, in any order; a whole number as it is written,
which `1.0` and `10e-1` are and `1e-400` is not) and its `embedding`:
exactly the manifest's dimensions, every member a finite number that is finite as a 4-byte float, and not zero in
every place as 4-byte floats; else `output`. A vector is given as a `Float32Array` of the numbers the service sent:
it is neither normalised nor refused for its norm, as in the reference.

**Deadline and cancellation.** An exchange that has not ended `deadlineMs` after it began fails as `deadline` and
is aborted. The exchange is the reading of the credential, the request, the answer's headers and the reading of its
body; the body that was read is decoded and checked after it, and that is not timed. A call whose caller's signal is aborted fails as `cancelled` and its request is aborted; a call whose signal is
aborted when it is made fails so before anything else, a declared `current` and a call with texts that would be
refused included. One call is one attempt for each request.

**Failures.** Everything is thrown as an `EmbeddingError`, whose `reason` is one of a closed set of values:

| `reason.kind` | With | The reference's code |
|---|---|---|
| `configuration` | `fault` | `config` |
| `credential` | `fault`: `unavailable`, `invalid` | `config` |
| `manifest` | `fault` | `model-identity` |
| `input` | `fault`, `index` | `invalid` |
| `transport` | | `model-transport` |
| `deadline` | `deadlineMs` | `model-timeout` |
| `cancelled` | | none: the cancellation of the caller's fibre |
| `status` | `status` | `model-http` |
| `response-bound` | `maxBytes` | `model-response-bound` |
| `stamp` | `stamp`: `absent`, `other` | `model-identity` |
| `not-json` | | `model-json` (for the manifest: `manifest` / `not-json`, as the reference turns it into `model-identity`) |
| `output` | `fault` | `model-output` |

### Where the port differs from the reference

- **No watch and no hold.** The reference's binding asks its service again at an interval, keeps an identity state
  and refuses calls while the service reports another manifest. Here `bound` only checks the stamp of every answer;
  when a manifest is adopted and what a changed one means is the consumer's.
- **No admission and no telemetry.** The reference's client has running slots, a queue (`model-busy`) and
  telemetry. Here the requests of a call are sent one after another, and calls are not limited.
- **`documents` splits.** The reference refuses more texts than `maxBatch` and a request beyond `maxRequestBytes`
  (`invalid`); here they become several requests. A single text beyond a bound is refused as there.
- **The failures are values of a kind**, not codes: the unreadable credential is told apart from the rest of
  `config`, a refused stamp from a refused manifest, and the stamp failure says whether a stamp was absent.
- **The manifest's deadline** is a parameter of the reference (10 s in production) and the constant
  `MANIFEST_DEADLINE_MS` here. The deadline of the question for the manifest includes the reading of the
  credential; in the reference only an embedding call's does.
- **The bounds of a configuration** are whole numbers up to 2^53 - 1 where the reference has 32-bit ones. The
  greatest `deadlineMs` is the reference client's day; the Nix option allows an hour.
- **Addresses** are read by Node's URL parser, and must begin, as written, with `http://` or `https://` and a host.
  The reference uses the parser of its HTTP library; texts that the two read differently were not looked for.
- **A credential with a character above U+00FF** is `credential` / `invalid`: `fetch` cannot put it into a header.
  The reference hands it to its HTTP library.
- **Decoding is not timed.** The reference's timeout encloses the decoding of an answer. Here the deadline bounds
  the exchange up to the last byte of the body; the size of the body is bounded, and its decoding and checking are
  not timed.
- **One connection for each request.** The exchange of `nodeEmbeddingDependencies()` opens a connection, sends
  `Connection: close` and keeps none; the reference's HTTP client keeps connections for further requests.
- **An answer of the largest size is examined in one piece**, without a pause: reading the indices as they are
  written costs about 0.6 s for an answer of 16 MB (1,024 vectors of 768 numbers), in which nothing else of the
  process runs.
- **The bound of an answer** is examined after each chunk, so up to one chunk is held beyond it; the reference
  reads one byte beyond it.
- **The size of a request** is that of the body this client sends, which escapes only what JSON requires. Whether
  the reference's JSON writer escapes more (U+007F to U+009F), and so counts more bytes for a text with such a
  character, was not examined.
- **Numbers of an answer.** Only a JSON number is a member of a vector or an index. Whether the reference's JSON
  library also takes a number that is written as a JSON string was not examined.

### Tests and the live check

`tests/embedding-manifest.test.ts` runs `shared/retrieval-core/src/test/resources/embedding-manifest-cases.json`, the
cases that the Scala reader and the model server's Python reader run (the flake check names the file in
`EMBEDDING_MANIFEST_CASES`). `tests/embedding-service.test.ts` runs the service over a scripted transport and a
clock that the test moves; `tests/embedding-http.test.ts` runs it with the dependencies of Node against a server on
the loopback interface and credential files in a temporary directory.

`live-check.mjs` is one run against a live service and no part of the flake check:

```bash
node live-check.mjs <operation URL> <manifest URL> <path of the credential file>
```

It prints the manifest's id, its dimensions and the lengths of its texts, whether the stamp of each answer equals
the id computed from the manifest, the vectors' lengths and norms, and whether a query is nearer to a sentence that
answers it than to an unrelated one. It prints no credential, and no text that the service chose (a model's name, a
revision, a prefix, a stamp), because a service can put into those what it was sent. Every line it prints passes
through one function that puts `<credential>` in the place of the credential's text.

## The search settings

`src/settings/` reads what a host's configuration says about the engine. Today that is one thing, the embedding
service. Home Manager writes it: the option `programs.pi.search.embedding` of `nix/hm/pi.nix` is the block of
`nix/lib/embedding-options.nix`, and when it is set the module writes `search-defaults.json` into Pi's agent
directory:

```json
{ "version": 1, "embedding": { "operationUrl": "…", "credentialFile": "…", "manifestUrl": "…", "model": null, … } }
```

`embedding` holds the fifteen members of `EmbeddingConfiguration` under their names, a member that is not stated as
`null`. With the option unset there is no file. An evaluation refuses two things: an identity that is stated in
both ways or in neither, and a credential file that is no absolute path outside the Nix store or that refers to a
store path. Everything else is checked when the profile is built, by this package: the file that Home Manager links
is the output of a derivation that reads the written JSON with `readSearchSettings` and gives the result to
`embeddingService`, without opening the credential file and without a request. A configuration that the reader or
the client refuses (the shape of an address, a manifest address of another origin, a bound, a declared identity, the
size of the file) fails the build of the profile, and the build's log has the reason as the table below names it.

```ts
import { embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, readSearchSettings } from '@ponygirls/pi-search';

const { embedding } = await readSearchSettings(agentDirectory, nodeSearchSettingsDependencies());
const service = embedding === null ? null : embeddingService(embedding, nodeEmbeddingDependencies());
```

**No file is the one case of no service.** `embedding` is `null` when nothing is at the file's path, and only then.
Everything else that is not a valid file throws `SearchSettingsError`, whose `reason` names the fault:

| `reason.kind` | When |
|---|---|
| `unreadable` | Something is at the path and could not be read: no permission, a link whose target is gone, or what is there is no regular file (a directory, a pipe) |
| `too-large` | The file has more than `MAX_SEARCH_SETTINGS_BYTES` bytes |
| `not-json` | The bytes are no JSON document in UTF-8 |
| `not-an-object` | The document (`object: 'file'`) or its `embedding` (`object: 'embedding'`) is no JSON object |
| `another-version` | `version` is a whole number written in digits, of any size, other than `SEARCH_SETTINGS_VERSION`; checked before the other members |
| `missing-member` | A member is not there; `member` names it |
| `unknown-member` | An object holds a member that the reader does not know; `object` says which object |
| `member-kind` | A member is no text, truth value or whole number as its kind asks; `null` only where a member may be unstated |
| `configuration-refused` | The members state a configuration that `embeddingService` refuses; `failure` is the client's reason |

A whole number is one written in digits only, as Nix writes it. An error holds nothing that the file wrote: no
value, and no name of a member that the reader does not know (`member` is one of the reader's own names).

The reader reads that one file through `SearchSettingsDependencies.readFileHead`, makes no request and does not
open the credential file; the client reads the credential at each request. `nodeSearchSettingsDependencies()` gives
the reader of a Node process. It asks whether anything is at the path of the path itself and not of what a link
there points to, because Home Manager writes the file as a link into the Nix store. It opens what is there without
waiting and reads only a regular file, so a pipe without a writer is `unreadable` and is not waited for.

`tests/settings.test.ts` holds the reader's cases. Two of them read the files that the module produced: the flake
check `pi-search-hm-eval` builds the module's file for a reported and a declared identity and keeps each with the
members as they were set, and the flake check of this package names that directory in `PI_SEARCH_SETTINGS_FILES`.
Those tests fail when the module and the reader drift apart, and without the variable. The same flake check shows
that the file's build fails, with the reason in its log, for three configurations that pass the evaluation: a batch
above `MAX_BATCH`, a manifest address of another origin, and a declared identity without a model.

## Semantic and hybrid search

```ts
import { openSemanticSearch, embeddingService, nodeEmbeddingDependencies } from '@ponygirls/pi-search';

const search = openSemanticSearch({
  index,
  service: embeddingService(configuration, nodeEmbeddingDependencies()),   // null: no service is configured
  texts: { text: (key, digest) => textOfTheDocument(key, digest) },        // the index stores no text
  dependencies: { clock: Date, graph: { clock: performance } },
});
let report = await search.step({ vectors: 2_000, milliseconds: 200 }, signal);   // again, at the consumer's own pace
const page = await search.hybrid('how the server restarts', { kind: 'all' }, { limit: 10, offset: 0 }, signal);
page.hits;      // [{ key, start, length, score }, ...]
page.pending;   // how many chunks in scope could not take part in the vector ranking
search.close();
```

`src/semantic/` is one object over an index. It learns which manifest the embedding service serves and binds the
index to it, embeds the chunks of the index in the background in steps that the consumer asks for, and answers
`semantic` and `hybrid` searches from the graph over the stored vectors. It makes no request of its own accord:
`step`, `semantic` and `hybrid` each make at most one.

### Which model an index is bound to

- **Adoption.** The first step learns the service's manifest (`EmbeddingService.current`) and adopts it for the
  life of the object: the manifest's document and the time by the clock given are recorded in the index (table
  `vector_adoption`, which lives and goes with the vectors), and everything the object embeds and ranks is in the
  space of that manifest's id. The space of an index is the one adopted last.
- **The same manifest as last time** is not adopted again: the adoption keeps its time, the stored vectors are
  used, and nothing is embedded again.
- **Another manifest than last time** is adopted. Its space has no vector yet, so the chunks are embedded again
  by the steps, and a search ranks in the new space only and counts what it lacks. The vectors of every other
  space are removed when, in one state of the store, every chunk without a vector in the adopted space belongs to
  an unavailable document (below, Removing the vectors of other spaces); until then they are all there.
- **Hold.** An object holds for the rest of its life when the service answers a request for documents or a query
  under another identity than the adopted one, or without a stamp (the client's `stamp` failure; hold
  `another-identity`), and when it finds that the index has adopted another manifest through another object (hold
  `superseded`): before a step's request, before a query, and inside the transactions that store vectors and
  remove spaces. An object that holds sends no text: a request of it that is out is ended, and one that has not
  left the client never leaves it. It stores no vector (also none of a request that was out when it began to
  hold), removes nothing, and refuses `semantic` and `hybrid` with its hold. The next object adopts what the service
  serves then. A failure of the kind of a stamp before a manifest is adopted is a failed request.
- **No service** (`service: null`): the status says so, a step does nothing, and both searches are refused
  (`not-configured`). The text half of the index is not touched, and the addon is not loaded.
- **The manifest cannot be learnt**: the status carries the client's failure, a step asks again after the wait
  (below), and both searches are refused (`not-adopted`, with that failure).

### `step(budget, signal)`

A step does, in this order: learns and adopts the manifest if that is still to do; else puts together one request
of chunks without a vector and stores the vectors that come back; lets the graph take in stored vectors
(`VectorGraph.advance`); removes the vectors of other spaces where the rule above allows.

- **At most one request to the service a step**, whatever the bounds of the client's configuration: the request
  for the manifest, or one request of at most 16 chunks (`CHUNKS_PER_REQUEST`), made by
  `BoundEmbedder.documentsInOneRequest`, which sends as many of the chunks as one request holds. Where that is
  fewer than the step put together, the vectors of those are stored and the next step goes on after the last of
  them. The step that learns the manifest sends no chunk. A second `step` while one is running is refused
  (`step-running`).
- **The chunks** are read in the order of the store (key, then start), from where the step before stopped
  (`Vectors.missingAfter`), so documents that cannot be embedded do not stand in the way of those after them.
- **The text of a chunk** is cut from the text that the consumer gives for the chunk's document
  (`TextSource.text(key, digest)`). The consumer is trusted: the text it gives for a key and a digest is taken to
  be the text it indexed under them. The package makes and compares no digest of a text; a digest is the
  consumer's own name for a text, of a form the package does not know. One cheap check guards against a bug of
  the consumer and is no proof of identity: cut by the chunk rule, the text must give exactly the chunks the index
  holds for the document. Another text that cuts at the same places passes it. The text asked for last is kept,
  so a document of many chunks is asked for and cut once.
- **Unavailable documents.** A document is unavailable when its text is null (`no-text`), does not cut into the
  index's chunks (`other-chunks`), or holds a chunk that the embedding client refuses before it sends anything
  (its `input` failure: beyond a bound of the configuration, or not encodable). Its chunks are passed over and
  counted (`status().unavailable`). It stays unavailable for the life of the object and is not asked for again;
  put again under another digest it is another document.
- **Storing.** The vectors of a request are stored a document at a time in one transaction, in which the object
  first looks whether the index has adopted another manifest meanwhile; it stores nothing then, and holds.
  `Vectors.put` refuses a chunk whose document was replaced or removed while its text was embedded; those vectors
  are dropped (`report.superseded`), the other documents of the request keep theirs, and the new text is embedded
  by a later step.
- **A failed request** (of the manifest or of chunks) is recorded in the status, and the next one is not made
  before a time that grows with each failure in a row: 2 s after the first, doubled each time, at most 5 minutes
  (`BACKOFF_FIRST_MILLISECONDS`, `BACKOFF_MAX_MILLISECONDS`), by the clock given. A success ends it. While it
  lasts, a step still lets the graph take in vectors. A step throws nothing that the service did; what is no
  failure of the embedding client (a broken invariant, an error of the store) is thrown.
- **The budget** is the graph's (`{ vectors, milliseconds }`, checked as there: `budget-out-of-range`). Its time is
  measured on the graph's clock and counts the work of the step, not its wait for the service. It bounds each
  part of the work that grows with the corpus, and not their sum: once it is spent, no further page of chunks is
  read from the store (256 at a time, `MISSING_PAGE_CHUNKS`), no further document is asked for and cut but the
  one of the first chunk of a page that the step has read (next point), and the proof before a removal (below)
  is not begun; the next step goes on where this one stopped. The graph gets the number of vectors, and what is
  left of the time, or the time of the budget anew where none is left (next point). Two things are outside it
  (What it costs, below): the graph's count of its live keys, and the proof once it has begun.
- **A step always moves on.** The time of the budget need not cover the reading of a page, which SQLite does not
  interrupt. A step that has read a page deals with the first chunk of it whatever time is left: it asks for that
  chunk's document and embeds the chunks of it that one request holds, or passes the document over as
  unavailable. The graph has its turn in every step that comes to it, which is every step but one that was
  cancelled, that holds, or that has no manifest yet: where the time was spent before its turn, by the reading
  of a page or by the text source, the graph gets the time of the budget anew. So a step that says `more: true`
  has embedded a chunk, passed one over, moved the place of its pass, let the graph take in a vector, or (a
  writer) discarded its graph to build it again. The exceptions: its request failed or was cancelled, it waits
  after a failure (`nextAttemptAt`), or it meets one of the limits below (What a budget must cover). Beyond its
  budget a step works at the most for the reading of one page, for one document (asked for, cut, and the vectors
  of its request stored), and for the time of the budget once more in the graph; what no budget bounds is said
  under What it costs.
- **Removing the vectors of other spaces.** A step whose pass came to the last chunk without a vector and found
  none to embed looks whether the index holds another space. Where it holds none, there is nothing to prove, and
  no later step looks again. Where it holds one, the step proves in one transaction that every chunk without a
  vector in the adopted space belongs to an unavailable document, and removes the other spaces in that
  transaction; where the proof fails (a document was put behind the pass, by this process or another), nothing is
  removed and the next pass begins at the first chunk.
- **The report** says what its step saw: `embedded` and `superseded` (chunks), `cancelled`, `more`, and
  `nextAttemptAt` (the time before which no request is made; null where one may be made now). `more: false` means
  that this step found no chunk to embed and nothing for the graph to take in (or that the object has no service,
  or holds). It is no promise about a later moment: another process, or a later `put`, adds work at any time, and
  a pass that went on from an earlier step has not seen what was put behind it. A consumer goes on calling `step`
  at its own pace for as long as the object is open; a page's `pending` and `status()` are computed when asked.
- **Cancelled or closed.** Cancellation is the caller's way to stop waiting for the service. A step whose signal
  is aborted before it begins, or while it waits for the service, reports `cancelled`, and nothing that the
  service answered after that is kept: no manifest is adopted, no vector stored, no failure or wait recorded, no
  hold begun. An abort after the last wait for the service may be too late: the step may complete. What a step
  found out by itself before it was cancelled (that a document is unavailable) stays. A step whose object is
  closed while its request is out reports `cancelled` too.

### `semantic` and `hybrid`

- **`semantic(query, scope, page, signal)`** embeds the query with the bound client (one request, also while the
  background waits after a failure), asks the graph for the nearest 100 chunks in scope (`LEG_WINDOW`,
  `VectorGraph.nearestHeld`) and returns the page of them: best first, each with the score of its stored vector.
- **`hybrid`** asks the word search (`words`: every word of the query in one chunk) for its best 100 for the same
  query and scope and joins the two answers by reciprocal rank: a chunk's score is the sum, over the legs that
  returned it, of 1 / (60 + its rank in that leg), ranks from 1 (`RECIPROCAL_RANK_CONSTANT`, the shared retrieval
  core's); higher first, equal scores by key (by code point), then start. A chunk that one leg alone returned has
  that leg's term alone. The page is of the best 100 of the join. The word leg, both counts and the graph's answer
  are read in one state of the store.
- **What the join is worth, as measured.** For a question written as a sentence no chunk holds every word, the
  word leg is empty and the page is that of `semantic`; for a query of a few words that a chunk holds, the word
  leg puts that chunk at the head. A word leg that ranks by any word of the query (`anyWords`) was tried in its
  place and taken out again: on 100 held-out questions in other words than their passages it put the target's
  document on the first page for 22 where `semantic` alone did for 41, and of 100 queries that quote their
  passage it kept 78 to 87 where `words` finds 98 to 100, because the join prefers a chunk that both legs rank in
  the middle to a chunk that one leg ranks first, and a sentence's words rank chunks that have nothing to do with
  it (`docs/drafts/20261205-1815-local-search-engine/semantic-check-2-results.md`). No join that beats its better
  leg has been measured here.
- **A scope** is everything, a set of keys or a set of groups, and means for both legs what it means for the word
  search: under groups, the chunks of the documents of the groups named. A page under groups is the page under the
  keys of those documents.
- **`pending`** is on every page: the chunks in scope without a vector in the adopted space, plus the vectors in
  scope that the graph does not hold yet (`Nearest.lacking`). `partial` is `pending > 0`: the answer was made
  without those chunks. A hybrid page ranks such a chunk by its words where it has them. No vector that the graph
  does not hold is ranked, under any scope: `nearestHeld` ranks a scope of few keys from the stored vectors only
  where the graph holds every one of them. The first part is counted in the store for every page, and the count
  looks up every chunk in scope (What it costs, below); a page of a reader leaves it out (One writer and many
  readers, below).
- **`ranked`** is how many chunks the ranking holds within the window; a page beyond them is refused, so an empty
  page means that nothing was ranked.
- **Refusals** (`SemanticRefusal`, with its `reason`), looked for in this order: `closed`; `cancelled` (the signal
  was aborted, before the call or while the query was out; nothing that the service answered after that is kept);
  `not-configured`; `held`;
  `not-adopted`; `query-too-long` (the bound of the word search, `MAX_QUERY_UNITS`); `blank-query` (nothing but
  white space); `limit-out-of-range` (1 to 100); `offset-out-of-range`; `beyond-window` (the page does not end
  within the first 100); for `hybrid`, `words-refused` with the word search's own refusal (a query without a word
  character, a word above its bound), before the query is sent anywhere; `embedding-failed` with the client's
  failure; `offset-beyond-ranked`. A search is never answered in another mode, and `hybrid` never with one leg
  because the other was refused or failed.

### Status and close

`status()` makes no request. It tells whether a service is configured; the adopted manifest, its space and the
time of its adoption (null before a step has learnt it); the chunks of the index, how many have a vector in the
adopted space, how many of those the graph holds, and how many chunks without a vector belong to unavailable
documents that the index still holds; the failure of the last request of the background and the time before
which no other is made; and the hold. `close()` closes the graph, of which nothing is kept; every later call is
refused (`closed`).

### One writer and many readers

```ts
import {
  GRAPH_SAVE_AFTER_VECTORS, GRAPH_SAVE_INTERVAL_MILLISECONDS, nodeGraphFiles, openSemanticReader, openSemanticWriter,
} from '@ponygirls/pi-search';

// The one process that embeds and writes the graph:
const writer = openSemanticWriter({
  index, service, texts, graphDirectory: '/path/to/graph',
  save: { afterVectors: GRAPH_SAVE_AFTER_VECTORS, intervalMilliseconds: GRAPH_SAVE_INTERVAL_MILLISECONDS },
  dependencies: { clock: Date, graph: { clock: performance }, files: nodeGraphFiles() },
});
await writer.step({ vectors: 2_000, milliseconds: 200 }, signal);   // embeds, stores, grows the graph, saves when due
writer.save();                                                       // now: before the process ends

// A process that answers:
const files = nodeGraphFiles();
const reader = openSemanticReader({ index, service, graphDirectory: '/path/to/graph', dependencies: { files } });
const scope = { kind: 'groups', groups };
const page = await reader.hybrid('how the server restarts', scope, { limit: 10, offset: 0 }, signal);
```

`openSemanticSearch` gives an object with a graph of its own, in memory, and that is all this section has said so
far. Where an index is too large for every process to build its graph, one process opens `openSemanticWriter` and
every other one `openSemanticReader`, over a graph as a file (above).

- **The writer** is a `SemanticSearch` in what is said above of adoption, steps, holds and refusals. Its pages
  differ in one thing: they rank as a reader's pages do (`VectorGraphWriter.nearestWithNewer`), the graph and the
  stored vectors in scope that the graph has not taken in yet, up to the bound, so a writer and a reader of one
  store rank the same vectors while neither is further behind than the bound. The second part of its `pending` is
  the stored vectors in scope beyond that bound, not every vector that its graph does not hold. Its graph is a
  `VectorGraphWriter` in `graphDirectory`: resumed from the saved file when the manifest is adopted, so a writer
  that starts again embeds nothing anew and takes into the graph only the vectors newer than the file. **A step
  saves when it is due**: after its graph took in vectors, where the graph has taken in at least
  `save.afterVectors` since it was saved or resumed, is not behind the saved one, and `save.intervalMilliseconds`
  have passed on the graph's clock since this object's last save. `GRAPH_SAVE_AFTER_VECTORS` (1,024) and
  `GRAPH_SAVE_INTERVAL_MILLISECONDS` (60,000) are the values for a consumer that has no reason for others: a
  reader ranks 1,024 newer vectors exactly in about the time of a search of the graph, and a save writes the
  whole graph. A policy that is not a whole number of vectors from 1 and a time from 0 is refused when the object
  is opened (`save-policy-out-of-range`). **`save()`** saves now, whatever the policy says, and counts for the
  interval. A save is outside a step's budget, and blocks. Both saves count the graph's keys that are not live
  first, and write nothing where the graph is discarded for them or is being built again (A graph as a file); a
  step whose due save discarded the graph reports `more`. `save()` returns null where nothing was written, also
  before a manifest is adopted. **`status()`** is the status above and `graph`: the writer's `state()` (the saved
  graph, `unsaved`, `behind`, `notResumed`), null until a manifest is adopted. What `VectorGraphRefusal`
  `another-writer` means is thrown by a step and by `save()`: the caller let two writers work on one index.
  `close()` saves nothing.
- **The reader** answers `semantic` and `hybrid` and has no `step`: it embeds no document, adopts nothing, and
  writes nothing in the store or the directory. It is bound, at its first call that needs it, to the manifest that
  the index adopted last, whose document the index records: it does not ask the service what it serves, and its
  one request is a search's query. Until the index has adopted a manifest its searches are refused
  (`not-adopted`, without a failure); where the service's configuration refuses that manifest, they are refused
  with the client's failure, and `status().failure` says it. It holds as every object does: when the service
  answers its query under another identity (`another-identity`), and when the index has adopted another manifest
  since (`superseded`; the next reader is bound to that one). Refusals are those of a search above, in the same
  order.
- **A reader's page** ranks by `VectorGraphReader.nearest`: the mapped graph, the vectors newer than it up to the
  bound, a scope of few vectors exactly. **Its `pending` is `Nearest.lacking` alone**: the stored vectors in scope
  that the ranking was made without, which is 0 while the writer keeps up. The chunks in scope that have no
  vector are not counted for a page, because that count looks up every chunk of the scope. They are asked apart:
  **`unembedded(scope)`**, which makes no request and is refused as a search is. It is the first part of `pending`
  as the other objects count it; the second part is each object's own, what its own ranking lacked. So where
  neither a writer nor a reader lacks a stored vector, the writer's page is the reader's page with
  `unembedded(scope)` as its `pending`.
- **A reader's `status()`** makes no request and no such count: whether a service is configured, the adopted
  manifest it is bound to (null: none adopted, or `failure`), the chunks of the index, the graph's `state()`
  (what is mapped, why the named graph is not, `newer`, `lacking`), and the hold.

### What this unit added to the other parts

- **`Vectors.missingAfter(after, limit)`**: the chunks without a vector that stand after a given one in the order
  of `missing` (a later key, or the same key at a later start), for a pass that sees each such chunk once.
- **`VectorGraph.nearestHeld(query, k, scope)`**: as `nearest`, but no vector that the graph does not hold is
  ranked. `nearest` ranks a scope of few keys from the stored vectors and reports nothing lacking; `nearestHeld`
  does so only where the graph holds every vector of the scope, asks the graph otherwise, and `lacking` is then
  what the answer was made without. `nearest` is as it was.
- **`BoundEmbedder.documentsInOneRequest(texts, signal)`**: the vectors of the first of the texts, as many as one
  request holds under the configuration's `maxBatch` and `maxRequestBytes`, by exactly one request. Every text is
  checked first, as `documents` checks it.
- **The embedding client sends nothing for an exchange that has ended** (its caller cancelled, or its deadline
  passed) while the credential file was read.

### What it costs, and its limits

- **The graph of an object with a graph of its own is built again by the steps of every start** (The graph,
  above). Until it holds a vector, the chunk is pending under scope `all`. A writer resumes from its file.
- **What the budget does not bound.** The graph counts its live keys at each `advance`, whatever its budget (40 ms
  for 20,000 vectors; The graph, above). The proof before a removal, once begun, is one transaction that lists
  the spaces with their vectors and counts the chunks and the vectors of the adopted space: it reads every chunk
  and every vector once, and runs only in a step that finds nothing to embed while the index holds another space.
  The budget is looked at between the pages of a pass, not inside SQLite: `Vectors.missing` reads the chunks from
  the first key on (40 ms for 20,000 chunks that all have vectors) to fill one page. Where few chunks lack a
  vector, the reading of a page scans to the end of the store: more than 250 ms at 345,000 chunks on a loaded
  host, in the trial of the session index. A step pays that once, whatever its budget.
- **What a budget must cover.** A step moves on with any budget that lets it read a page (above); three things
  need more of it. A step reads its first page only if time is left after its look at the adoption of the index,
  which reads one row: a budget that is spent before that reads no page, moves nothing and says `more: true` at
  every call. The vectors of other spaces are removed only by a step whose budget outlasts the reading
  of its page and the graph's turn: the proof before the removal is not begun once the time is spent. A step
  that would have begun it says `more: false` where the graph lacks nothing, so nothing spins, but the other
  spaces stay. And the graph in memory of `openSemanticSearch` counts its live keys inside the time of its turn,
  before it takes in a vector (0.7 s for 339,000; A graph as a file, above): at a size where the count outlasts
  the budget the graph takes nothing in, and its steps say `more: true` for as long as it lacks a vector. That
  is read from the code, not measured. A writer does not count in its turn, which is one more reason why an
  index of that size has one process that writes the graph.
- **A request that holds fewer chunks than its step put together** (a client whose requests are smaller than
  `CHUNKS_PER_REQUEST`) makes the next step ask the source again for the documents of the chunks that were not
  sent: only the text asked for last is kept, and the pass had read on beyond them.
- **A scope of few keys is asked of the graph while the graph is behind in it**, which costs what a large scope
  costs (The graph, above); when the graph holds the scope it is ranked exactly, as before.
- **`status()` counts in the store** and asks the graph one question to learn what it lacks. The count is
  `Vectors.counts` under scope `all`, which looks up a document and a chunk for every chunk of the index: about
  0.7 s at 339,000 chunks (0.5 s with vectors of 128 dimensions; the lookups are most of the cost, not the size of
  the vectors). So `status()` is as dear as a small search only for a small index. A reader's `status()` leaves
  the count out.
- **Every page of a `SemanticSearch` and of a writer pays the same count for its scope**, for the first part of
  `pending`: about 0.7 s under scope `all` at 339,000 chunks, 0.28 s under groups that hold 100,000, 3 ms under
  one group of 1,000. An index over the columns that the count reads was tried and brought it to 0.43 s and
  0.2 s, for 39 MB more in a store of 785 MB and 8 % more time for a `Vectors.put`; it is not made. A reader's
  page does not count; `unembedded(scope)` costs the same when it is asked.
- **A step blocks the process** while it reads texts, stores vectors and lets the graph work; its budget bounds
  the pages read, the texts asked for and the graph, not the storing of at most 16 vectors, one page, or one text
  that is being cut. Each of these parts is bounded, not their sum: a step whose page takes all its time still
  asks for one document, stores its vectors, and lets the graph work for the time of the budget once more.
- **An unavailable document is not looked at again** by the object that found it so, also where the consumer
  could give its text later. The next object asks again.
- **The time of an adoption and of the next attempt** are readings of the clock given; a clock that is set back
  makes a wait longer.
- **Two objects of different services on one index** do not share it: the one whose manifest was adopted last
  works, the other holds.

### Tests

`tests/semantic-search.test.ts`, `tests/semantic-adoption.test.ts` and `tests/semantic-background.test.ts` run the
object over a real store and a real graph, in memory and in a directory, with a scripted embedding service
(`tests/semantic-support.ts`): the vector of a text is made of its words, so texts that share words are near; it
fails in the client's ways, serves another manifest, and waits until a test lets it answer. The clocks move when
a test moves them, and one of them lets a test act between two pieces of a step's work.
`tests/semantic-exchange.test.ts` runs the object over the embedding client itself and a scripted transport, and
counts what reaches the service request by request. `tests/semantic-progress.test.ts` lets the whole time of a
step's budget pass inside every reading of a page of chunks without a vector, on a clock that the test moves,
through `openSemanticSearch` and through `openSemanticWriter`: every chunk is embedded and in the graph after one
step for the manifest, one for each document and one that finds none left; documents without a text are passed
over one a step and asked for once; the graph's turn in such a step takes in a vector and ends with the time of
the budget; and after one such step, a request that holds a part of its chunks leaves no chunk without a vector
and asks for no document more than twice.
